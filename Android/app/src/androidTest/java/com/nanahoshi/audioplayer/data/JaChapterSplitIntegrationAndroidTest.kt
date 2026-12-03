package com.nanahoshi.audioplayer.data

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.asmr.AsmrClient
import com.nanahoshi.audioplayer.asmr.WorkFacts
import com.nanahoshi.audioplayer.bilibili.BilibiliClient
import com.nanahoshi.audioplayer.data.db.AppDatabase
import com.nanahoshi.audioplayer.data.db.DownloadEntity
import com.nanahoshi.audioplayer.data.db.DownloadStatus
import com.nanahoshi.audioplayer.data.db.FolderEntity
import com.nanahoshi.audioplayer.data.db.JaChapterSplitEntity
import com.nanahoshi.audioplayer.data.db.JaDownloadEntryEntity
import com.nanahoshi.audioplayer.data.db.JaDownloadWorkEntity
import com.nanahoshi.audioplayer.data.db.TrackEntity
import com.nanahoshi.audioplayer.data.db.TrackSubtitleBindingEntity
import com.nanahoshi.audioplayer.data.db.TrackSubtitleKind
import com.nanahoshi.audioplayer.data.db.TranslationJobEntity
import com.nanahoshi.audioplayer.data.db.WhisperJobEntity
import com.nanahoshi.audioplayer.data.split.SplitFormat
import com.nanahoshi.audioplayer.dlsite.DlsiteClient
import com.nanahoshi.audioplayer.japaneseasmr.JA_WORK_DOWNLOAD
import com.nanahoshi.audioplayer.japaneseasmr.JaArticle
import com.nanahoshi.audioplayer.japaneseasmr.JaCandidate
import com.nanahoshi.audioplayer.japaneseasmr.JaChapter
import com.nanahoshi.audioplayer.japaneseasmr.JaChapterState
import com.nanahoshi.audioplayer.japaneseasmr.JaFailure
import com.nanahoshi.audioplayer.japaneseasmr.JaMediaRef
import com.nanahoshi.audioplayer.japaneseasmr.JaPostRef
import com.nanahoshi.audioplayer.japaneseasmr.JaWorkChapterSnapshot
import com.nanahoshi.audioplayer.japaneseasmr.JapaneseAsmrClient
import com.nanahoshi.audioplayer.japaneseasmr.JapaneseAsmrException
import com.nanahoshi.audioplayer.japaneseasmr.jaFileSha256
import com.nanahoshi.audioplayer.japaneseasmr.jaHash
import com.nanahoshi.audioplayer.japaneseasmr.jaWorkPathKey
import com.nanahoshi.audioplayer.playback.BiliPlaybackDataSource
import com.nanahoshi.audioplayer.playback.SubtitleSource
import com.nanahoshi.audioplayer.playback.overlayFileName
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.text.UserFacingException
import com.nanahoshi.audioplayer.youtube.YouTubeClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class JaChapterSplitIntegrationAndroidTest {
    @Test fun realFormatsPublishAndMiddleChapterDecodesIndependently() = runBlocking {
        for (format in SplitFormat.entries) {
            withSource(format) {
                val preview = center.preview(track)
                assertNull(preview.unsupportedReason)
                assertEquals(format, preview.format)
                assertEquals(3, preview.slices.size)
                assertFalse(preview.hasExistingSplits)

                val completed = split()
                assertEquals(3, completed.createdOrUpdatedCount)
                val rows = active()
                val middle = rows[1]
                assertEquals(2, middle.chapterIndex)
                assertEquals(rows[0].actualEndUs, middle.actualStartUs)
                assertEquals(rows[2].actualStartUs, middle.actualEndUs)
                assertEquals(jaHash("${middle.sourceSha256}|${middle.actualStartUs}|${middle.actualEndUs}").take(16),
                    middle.contentVersion)
                assertTrue(center.preview(track).hasExistingSplits)
                val middleTrack = db.tracks().getById(requireNotNull(middle.trackId))!!
                assertEquals(completed.folderId, middleTrack.folderId)
                assertOfflinePlayback(middleTrack, assertExists = true)
                comparePcm(format, file, middle)
            }
        }
    }

    @Test fun resplitReusesTracksAndRetainsReferencedVersionsWhenBoundariesOrContentChange() = runBlocking {
        withSource(SplitFormat.WAV) {
            val first = split()
            val initial = active()
            val firstTrack = requireNotNull(initial[0].trackId)
            val playlist = library.createPlaylist("Fixture")
            library.addTracksToPlaylist(playlist, listOf(firstTrack))
            val queueId = library.appendQueue(listOf(firstTrack)).single()
            val binding = TrackSubtitleBindingEntity(trackId = firstTrack, kind = TrackSubtitleKind.GENERATED, updatedAt = 1)
            db.trackSubtitles().upsert(binding)

            val repeated = split()
            assertEquals(first.folderId, repeated.folderId)
            assertEquals(3, repeated.reusedCount)
            assertEquals(initial.map { it.trackId }, active().map { it.trackId })
            assertEquals(firstTrack, db.playlists().tracks(playlist).single().trackId)
            assertTrue(library.playlistTracks(playlist).single().remoteUrl.isJaSplitIdentity())
            assertEquals(queueId, db.queue().firstIdForTrack(firstTrack))
            assertEquals(TrackSubtitleKind.GENERATED, db.trackSubtitles().getForTrack(firstTrack)?.kind)
            assertTrue(initial.none { File(requireNotNull(it.localPath)).exists() })

            val repeatedRows = active()
            val ordered = library.orderedSelection(first.folderId, emptySet(), repeatedRows.mapNotNull { it.trackId }.toSet(), LibrarySort.NAME)
            assertEquals(repeatedRows.map { it.trackId }, ordered.map { it.id })
            library.persistJapaneseChapterSnapshotNow(post.postId, post.rj, snapshot(2_300))
            val changed = split()
            assertEquals(1, changed.reusedCount)
            val withNewBoundary = active()
            assertNotEquals(repeatedRows[0].contentVersion, withNewBoundary[0].contentVersion)
            assertNotEquals(repeatedRows[1].contentVersion, withNewBoundary[1].contentVersion)
            assertEquals(repeatedRows[2].trackId, withNewBoundary[2].trackId)
            val retained = db.jaChapterSplits().entryForTrack(firstTrack)!!
            assertFalse(retained.active)
            val selectedIds = (withNewBoundary + retained).mapNotNull { it.trackId }
            val selected = library.orderedSelection(first.folderId, emptySet(), selectedIds.toSet(), LibrarySort.NAME)
            assertEquals(selectedIds, selected.map { it.id })
            assertTrue(File(requireNotNull(retained.localPath)).isFile)
            assertOfflinePlayback(db.tracks().getById(firstTrack)!!, assertExists = true)
            assertNull(db.tracks().getById(requireNotNull(repeatedRows[1].trackId)))
            assertFalse(File(requireNotNull(repeatedRows[1].localPath)).exists())

            writeWav(file, phaseOffset = 0.7)
            val entry = db.jaDownloads().entry(post.rj, file.name)!!
            db.jaDownloads().saveEntries(listOf(entry.copy(sha256 = jaFileSha256(file))))
            assertEquals(0, split().reusedCount)
            assertTrue(active().none { row -> withNewBoundary.any { it.contentVersion == row.contentVersion } })
            assertEquals(firstTrack, db.playlists().tracks(playlist).single().trackId)
            assertNotNull(db.trackSubtitles().getForTrack(firstTrack))
            assertTrue(File(requireNotNull(retained.localPath)).isFile)
        }
    }

    @Test fun deletesOnlySelectedAudioAndSubtitlesAndRestoresOnlyPublishedActiveChapters() = runBlocking {
        withSource(SplitFormat.WAV) {
            split()
            val (a, b, c) = active()
            val trackA = db.tracks().getById(requireNotNull(a.trackId))!!
            val trackB = db.tracks().getById(requireNotNull(b.trackId))!!
            val overlayA = overlay(trackA)
            val overlayB = overlay(trackB)
            val originalOverlay = overlay(track)
            val generatedA = generated(trackA, "aabc")
            val generatedB = generated(trackB, "bbcd")
            val originalGenerated = generated(track, "ccde")

            subtitles.discardStored(trackA.id, a.localPath, trackA.remoteUrl)
            assertFalse(overlayA.exists())
            assertFalse(generatedA.exists())
            assertTrue(overlayB.isFile && originalOverlay.isFile && generatedB.isFile && originalGenerated.isFile)
            assertTrue(File(requireNotNull(a.localPath)).isFile)

            overlay(trackA)
            val catalog = StoredCatalog(context, db, subtitles)
            val orphan = File(jaSplitRoot(context.filesDir), "${post.rj}/staging/orphan/unpublished.wav")
                .apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1)) }
            assertFalse(catalog.list().any { it.path == orphan.path })
            val listed = catalog.list().filter { it.kind == StoredKind.AUDIO }
            val itemB = listed.single { it.remoteUrl == trackB.remoteUrl }
            assertEquals(TrackSource.JAPANESE_ASMR, itemB.source)
            assertEquals(trackB.id, itemB.trackId)
            assertEquals(post.postId, itemB.workKey)
            assertEquals(post.rj, itemB.workCode)
            assertEquals(3, listed.count { it.remoteUrl.isJaSplitIdentity() })
            val aliasA = File(File(requireNotNull(a.localPath)).parentFile, "./${a.fileName}")
            db.jaChapterSplits().saveEntries(listOf(a.copy(localPath = aliasA.path)))
            assertEquals(1, deleteLocalCopies(db, context.filesDir, subtitles, listOf(trackA), deleteSubtitles = false).deleted)
            assertNull(db.jaChapterSplits().entryForTrack(trackA.id)?.localPath)
            assertNull(db.tracks().getById(trackA.id)?.localUri)
            assertTrue(overlayA.isFile)

            catalog.delete(listOf(itemB), deleteSubtitles = true)
            assertNull(db.jaChapterSplits().entryForTrack(trackB.id)?.localPath)
            assertNull(db.tracks().getById(trackB.id)?.localUri)
            assertOfflinePlayback(trackB, assertExists = false)
            assertFalse(File(itemB.path).exists() || overlayB.exists() || generatedB.exists())
            assertTrue(file.isFile && originalGenerated.isFile && originalOverlay.isFile && overlayA.isFile)
            center.cleanup()
            assertFalse(orphan.exists())

            library.deleteItems(emptyList(), listOf(rootId))
            assertTrue(active().all { it.trackId == null && it.folderId == null })
            val detached = catalog.list().single { it.kind == StoredKind.AUDIO && it.path == c.localPath }
            assertNull(detached.trackId)
            assertTrue(detached.remoteUrl.isJaSplitIdentity())
            assertEquals(post.postId, detached.workKey)
            val restoredRoot = library.importJapaneseAsmrPost(article).rootId
            val restored = active().single { it.trackId != null }
            assertEquals(c.contentVersion, restored.contentVersion)
            assertEquals(c.localPath, restored.localPath)
            val folder = db.folders().get(requireNotNull(restored.folderId))!!
            assertEquals(restoredRoot, folder.parentId)
            assertEquals(restoredRoot, folder.asmrWorkId)
            assertEquals(TrackSource.JAPANESE_ASMR.name, folder.contentSource)
            assertTrue(File(requireNotNull(c.localPath)).isFile)

            library.deleteItems(emptyList(), listOf(restoredRoot))
            val onlineRoot = library.saveOnlineWork(
                WorkFacts(post.title, "", emptyList(), emptyList(), "", post.rj),
                null, null, emptyList(), listOf(post), TrackSource.JAPANESE_ASMR, selectedArticle = article,
            )
            val relinked = active().single { it.trackId != null }
            assertEquals(c.contentVersion, relinked.contentVersion)
            assertEquals(onlineRoot, db.folders().get(requireNotNull(relinked.folderId))?.parentId)
        }
    }

    @Test fun cleanupReclaimsInactiveSplitsReferencedOnlyByFailedSubtitleJobs() = runBlocking {
        withSource(SplitFormat.WAV) {
            split()
            val (translated, failed, active) = active()
            val dao = db.jaChapterSplits()
            val translatedPath = requireNotNull(translated.localPath)
            val failedPath = requireNotNull(failed.localPath)
            dao.saveEntries(listOf(translated.copy(active = false), failed.copy(active = false)))
            db.translations().insert(TranslationJobEntity(
                title = translated.title, trackId = null, remoteUrl = null, queueItemId = null,
                status = DownloadStatus.DONE, error = null, localUri = translatedPath,
            ))
            db.translations().insert(TranslationJobEntity(
                title = failed.title, trackId = failed.trackId, remoteUrl = null, queueItemId = null,
                status = DownloadStatus.FAILED, error = "fixture", localUri = failedPath,
            ))
            db.whisper().insert(WhisperJobEntity(
                title = failed.title, fingerprint = "failed", trackId = failed.trackId, localPath = failedPath,
                remoteJobId = null, status = DownloadStatus.FAILED, progress = 0f, error = "fixture", awaitRemoteUrl = null,
            ))

            center.cleanup()

            assertEquals(listOf(translated.contentVersion), dao.inactiveEntries().map { it.contentVersion })
            assertNotNull(db.tracks().getById(requireNotNull(translated.trackId)))
            assertTrue(File(translatedPath).isFile)
            assertNull(db.tracks().getById(requireNotNull(failed.trackId)))
            assertFalse(File(failedPath).exists())
            assertTrue(File(requireNotNull(active.localPath)).isFile)
        }
    }

    @Test fun resplitReclaimsRetiredAudioAsSubtitleJobsFinish() = runBlocking {
        withSource(SplitFormat.WAV) {
            split()
            val initial = active()
            val (done, queued, running) = initial.map { db.tracks().getById(requireNotNull(it.trackId))!! }
            val generatedFile = generated(done, "completed")
            val overlayFile = overlay(done)
            db.translations().insert(TranslationJobEntity(
                title = done.title, trackId = done.id, remoteUrl = done.remoteUrl, queueItemId = null,
                status = DownloadStatus.DONE, error = null, localUri = done.localUri,
            ))
            val queuedJob = db.whisper().insert(WhisperJobEntity(
                title = queued.title, fingerprint = "queued", trackId = queued.id, localPath = queued.localUri,
                remoteJobId = null, status = DownloadStatus.QUEUED, progress = 0f, error = null,
                awaitRemoteUrl = queued.remoteUrl,
            ))
            val runningJob = db.translations().insert(TranslationJobEntity(
                title = running.title, trackId = running.id, remoteUrl = running.remoteUrl, queueItemId = null,
                status = DownloadStatus.RUNNING, error = null, localUri = running.localUri,
            ))

            assertEquals(3, split().reusedCount)
            val (donePath, queuedPath, runningPath) = initial.map { File(requireNotNull(it.localPath)) }
            assertFalse(donePath.exists())
            assertTrue(queuedPath.isFile)
            assertTrue(runningPath.isFile)

            center.cleanup()
            assertTrue(queuedPath.isFile)
            assertTrue(runningPath.isFile)
            assertEquals(1, db.whisper().finishIfActive(queuedJob))
            assertEquals(1, db.translations().finishIfActive(runningJob))
            center.cleanup()

            assertFalse(queuedPath.exists())
            assertFalse(runningPath.exists())
            assertEquals(initial.map { it.trackId }, active().map { it.trackId })
            assertTrue(active().all { File(requireNotNull(it.localPath)).isFile })
            assertTrue(generatedFile.isFile)
            assertTrue(overlayFile.isFile)
        }
    }

    @Test fun batchDownloadSkipsSplitsButSingleTrackDownloadRejectsThem() = runBlocking {
        withSource(SplitFormat.WAV) {
            split()
            val splitTracks = active().map { requireNotNull(db.tracks().getById(requireNotNull(it.trackId))) }
            val onlineTrack = library.tracksIn(rootId).single { it.id != track.id }
            val serviceStarts = Channel<Long>(Channel.UNLIMITED)
            val downloads = DownloadCenter(
                context, db, library.asmr, library.dlsite, library.bilibili,
                YouTubeClient({ null }, { _, _, _ -> error("Unexpected solver") }), library, subtitles,
                startService = { _, requestId -> serviceStarts.trySend(requestId).isSuccess },
            )
            try {
                suspend fun <T> prepare(block: suspend () -> T): T = withTimeout(5_000) {
                    val result = async { block() }
                    checkNotNull(downloads.requests.take(serviceStarts.receive())).launchIn(this).start()
                    result.await()
                }
                val splitTrack = splitTracks.first()
                val singleFailure = prepare {
                    runCatching { downloads.enqueue(listOf(splitTrack), skipSplits = false) }
                }.exceptionOrNull()
                assertEquals(TextRef.Res(R.string.ja_split_download_unavailable), (singleFailure as? UserFacingException)?.userText)
                assertEquals(0, prepare { downloads.enqueue(listOf(splitTrack)) })
                assertEquals(0, prepare { downloads.enqueue(splitTracks) })
                assertEquals(1, prepare { downloads.enqueue(splitTracks + onlineTrack) })
                assertEquals(onlineTrack.id, db.downloads().active().single().trackId)

                val workno = "RJ654321"
                val dlsiteFolder = db.folders().insert(FolderEntity(name = workno, position = 0, asmrSourceId = workno))
                val dlsiteTrack = TrackEntity(
                    source = TrackSource.DLSITE, title = "Original", artist = null, durationMs = 1000,
                    coverUri = null, localUri = null, bvid = null, cid = null, page = null, addedAt = 0,
                    folderId = dlsiteFolder,
                ).let { it.copy(id = db.tracks().insert(it)) }

                assertEquals(1, prepare { downloads.enqueueWithDlsiteArchives(listOf(workno), listOf(dlsiteTrack, splitTrack)) })
                val active = db.downloads().active()
                assertEquals(2, active.size)
                val archive = active.single { it.kind == "DLSITE_ARCHIVE" }
                assertEquals(workno, archive.workKey)
                assertEquals(DownloadStatus.QUEUED, archive.status)
                assertFalse(active.any { it.trackId == splitTrack.id })
            } finally {
                downloads.close()
            }
        }
    }

    @Test fun startupCancellationBusyDownloadAndTransactionFailureLeavePublishedStateIntact() = runBlocking {
        withSource(SplitFormat.WAV, cleanup = false) {
            val cancelled = awaitEvent { id -> center.cancel(id) }
            assertTrue(cancelled is SplitEvent.Cancelled)
            assertTrue(active().isEmpty())

            center.markStartupSkipped(IllegalStateException("fixture"))
            val download = db.downloads().insert(DownloadEntity(
                trackId = 0, title = "Work", bytesDone = 0, bytesTotal = 0, status = DownloadStatus.RUNNING,
                error = null, workKey = post.rj, kind = JA_WORK_DOWNLOAD,
            ))
            val busy = awaitEvent() as SplitEvent.Failed
            assertEquals(TextRef.Res(R.string.ja_split_download_busy), busy.reason)
            db.downloads().stopActive(download, "fixture")

            split()
            val before = active()
            val publishedPaths = storedSplitPaths()
            val sourceHash = jaFileSha256(file)
            withContext(Dispatchers.IO) {
                db.openHelper.writableDatabase.execSQL(
                    "CREATE TRIGGER abort_split BEFORE INSERT ON tracks WHEN NEW.remoteUrl LIKE 'japaneseasmr://split?%' " +
                        "BEGIN SELECT RAISE(ABORT, 'fixture'); END",
                )
            }
            library.persistJapaneseChapterSnapshotNow(post.postId, post.rj, snapshot(2_300))
            val failure = awaitEvent() as SplitEvent.Failed
            assertEquals(TextRef.Res(R.string.ja_split_output_failed), failure.reason)
            assertEquals(before, active())
            assertEquals(publishedPaths, storedSplitPaths())
            assertEquals(sourceHash, jaFileSha256(file))
        }
    }

    private class Fixture(
        val context: Context,
        val db: AppDatabase,
        val library: LibraryRepository,
        val center: JaChapterSplitCenter,
        val subtitles: SubtitleSource,
        val playback: BiliPlaybackDataSource,
        val post: JaPostRef,
        val article: JaArticle,
        val rootId: Long,
        val track: TrackEntity,
        val file: File,
    ) {
        suspend fun awaitEvent(afterStart: (String) -> Unit = {}): SplitEvent = withTimeout(45_000) {
            val event = async(start = CoroutineStart.UNDISPATCHED) { center.events.first() }
            afterStart(center.startSplit(track))
            event.await()
        }

        suspend fun split(): SplitCompletion {
            val event = awaitEvent()
            assertTrue(event.toString(), event is SplitEvent.Completed)
            return (event as SplitEvent.Completed).completion
        }

        suspend fun active() = db.jaChapterSplits().activeEntriesForSource(post.rj, jaWorkPathKey(file.name))

        fun storedSplitPaths() = jaSplitRoot(context.filesDir).walkTopDown().filter { it.isFile }.map { it.path }.toSet()

        fun overlay(track: TrackEntity): File =
            File(context.filesDir, "subtitles/${overlayFileName(track.id, track.remoteUrl, track.localUri, null)}")
                .apply { parentFile?.mkdirs(); writeText("[]") }

        suspend fun generated(track: TrackEntity, fingerprint: String): File {
            db.whisper().insert(WhisperJobEntity(title = track.title, fingerprint = fingerprint, trackId = track.id,
                localPath = track.localUri, remoteJobId = null, status = DownloadStatus.DONE, progress = 1f, error = null,
                awaitRemoteUrl = track.remoteUrl))
            return subtitles.generatedFile(fingerprint).apply { parentFile?.mkdirs(); writeText("[]") }
        }

        suspend fun assertOfflinePlayback(track: TrackEntity, assertExists: Boolean) = withContext(Dispatchers.IO) {
            val spec = DataSpec(Uri.parse(track.remoteUrl))
            try {
                if (assertExists) {
                    assertTrue(playback.open(spec) > 0)
                    assertEquals(4, playback.read(ByteArray(4), 0, 4))
                } else {
                    val failure = runCatching { playback.open(spec) }.exceptionOrNull()
                    assertEquals(JaFailure.SPLIT_FILE_MISSING, (failure as? JapaneseAsmrException)?.failure)
                }
            } finally {
                playback.close()
            }
        }
    }

    private suspend fun withSource(
        format: SplitFormat,
        cleanup: Boolean = true,
        block: suspend Fixture.() -> Unit,
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val storage = File(app.cacheDir, "split-integration-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = storage
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val credentials = CredentialStore(context)
            val bili = BilibiliClient(credentials)
            val asmr = AsmrClient()
            val dlsite = DlsiteClient(credentials)
            val center = JaChapterSplitCenter(context, db, scope)
            val library = LibraryRepository(context, db, bili, asmr, dlsite, jaChapterSplits = center)
            val subtitles = SubtitleSource(context, db, bili, asmr)
            val local = FileDataSource()
            val offline = BiliPlaybackDataSource(local, local,
                OkHttpClient.Builder().addInterceptor { error("Unexpected network request") }.build(),
                bili, asmr, dlsite, db, YouTubeClient({ null }, { _, _, _ -> error("Unexpected solver") }), storage)
            val post = JaPostRef("7291", "RJ01234567", "Split integration", null, JapaneseAsmrClient.postUrl("7291"), null)
            val article = JaArticle(post, emptyList(),
                listOf(JaMediaRef("fixture", "Full audio", listOf(JaCandidate("https://audio.invalid/full", null)), emptyList())),
                workChapters = snapshot(2_000))
            val rootId = library.importJapaneseAsmrPost(article).rootId
            val file = File(storage, "japaneseasmr-downloads/${post.rj}/files/${UUID.randomUUID()}/source.${format.name.lowercase()}")
                .apply { parentFile?.mkdirs() }
            if (format == SplitFormat.WAV) {
                writeWav(file)
            } else {
                instrumentation.context.assets.open("japaneseasmr/chapter-split/${file.name}").use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
            }
            val track = TrackEntity(source = TrackSource.JAPANESE_ASMR, title = file.name, artist = "Fixture",
                durationMs = 6_000, coverUri = null, localUri = file.path, bvid = null, cid = null, page = null, addedAt = 0,
                folderId = rootId, remoteUrl = jaWorkFileIdentity(post.rj, file.name), asmrWorkId = rootId)
            val saved = track.copy(id = db.tracks().insert(track))
            db.jaDownloads().saveWork(JaDownloadWorkEntity(post.rj, rootId, post.postId, null, 0))
            db.jaDownloads().saveEntries(listOf(JaDownloadEntryEntity(post.rj, post.postId, file.name, "AUDIO",
                file.length(), jaFileSha256(file), file.path, null, trackId = saved.id)))
            if (cleanup) center.cleanup()
            Fixture(context, db, library, center, subtitles, offline, post, article, rootId, saved, file).block()
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
            db.close()
            storage.deleteRecursively()
        }
    }

    private fun comparePcm(format: SplitFormat, source: File, middle: JaChapterSplitEntity) {
        val original = readPcm(source)
        val cold = readPcm(File(requireNotNull(middle.localPath)))
        val start = pcmIndex(middle.actualStartUs)
        val end = pcmIndex(middle.actualEndUs)
        if (format == SplitFormat.WAV) {
            assertArrayEquals(original.copyOfRange(start, end), cold, 0f)
            return
        }
        // Platform decoders can expose encoder priming. Align once using an interior window.
        assertTrue("Decoded length was ${cold.size}", abs(cold.size - (end - start)) <= 1_600)
        val window = 4_800
        val interior = 2_400
        val alignment = (-768..768).maxBy { offset ->
            correlation(cold, interior, original, start + interior + offset, window)
        }
        for (position in listOf(interior, 14_400)) {
            val score = correlation(cold, position, original, start + position + alignment, window)
            assertTrue("$format decoded window at $position correlated at $score", score > 0.97)
        }

        // The sweep begins immediately, so its onset locates the audible origin in the full decode.
        val onset = original.indexOfFirst { abs(it) > 0.05f }
        assertTrue("$format source onset at $onset", onset in 0..768)
        val chapterStart = onset - alignment
        val chapterEnd = chapterStart + end - start
        val tolerance = 64 // 4 ms at 16 kHz for decoder and resampling alignment.
        assertTrue("$format decoded chapter starts at $chapterStart", chapterStart >= -tolerance)
        assertTrue("$format decoded chapter ends at $chapterEnd of ${cold.size}", chapterEnd <= cold.size + tolerance)
        val seamWindow = 512
        for (position in listOf(chapterStart + tolerance, chapterEnd - tolerance - seamWindow)) {
            val score = correlation(cold, position, original, start + position + alignment, seamWindow)
            assertTrue("$format decoded seam at $position correlated at $score", score > 0.97)
        }
    }

    private fun correlation(a: FloatArray, aStart: Int, b: FloatArray, bStart: Int, length: Int): Double {
        var product = 0.0
        var aEnergy = 0.0
        var bEnergy = 0.0
        for (offset in 0 until length) {
            val x = a[aStart + offset].toDouble()
            val y = b[bStart + offset].toDouble()
            product += x * y
            aEnergy += x * x
            bEnergy += y * y
        }
        return product / sqrt(aEnergy * bEnergy)
    }

    private fun readPcm(file: File): FloatArray = AudioPcmReader(file).use { reader ->
        val samples = mutableListOf<Float>()
        while (true) {
            val chunk = reader.readChunk(4096) ?: break
            samples += chunk.asList()
        }
        samples.toFloatArray()
    }

    private fun pcmIndex(us: Long): Int = (us * 16_000 / 1_000_000).toInt()

    private companion object {
        fun snapshot(middleStart: Long) = JaWorkChapterSnapshot(
            JaChapterState.READY, listOf(JaChapter(0, "Zulu"), JaChapter(middleStart, "Alpha"), JaChapter(4_000, "Middle")), "fixture",
        )

        fun writeWav(file: File, phaseOffset: Double = 0.0) {
            val rate = 16_000
            val frames = rate * 6
            val bytes = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN)
            bytes.put("RIFF".toByteArray()).putInt(36 + frames * 2)
            bytes.put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            bytes.putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            bytes.put("data".toByteArray()).putInt(frames * 2)
            var phase = phaseOffset
            repeat(frames) { index ->
                val time = index.toDouble() / rate
                phase += 2 * PI * (211 + 45 * time + 22 * sin(3 * time)) / rate
                val modulation = 0.67 + 0.25 * sin(2 * PI * 2.4 * time)
                bytes.putShort((modulation * (8800 * sin(phase) + 2700 * sin(3.1 * phase) + 900 * sin(7.3 * phase))).toInt().toShort())
            }
            file.writeBytes(bytes.array())
        }
    }
}
