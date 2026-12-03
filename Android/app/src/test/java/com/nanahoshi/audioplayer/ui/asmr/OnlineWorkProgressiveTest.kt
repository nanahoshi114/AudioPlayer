package com.nanahoshi.audioplayer.ui.asmr

import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.asmr.AsmrErrorKind
import com.nanahoshi.audioplayer.asmr.AsmrException
import com.nanahoshi.audioplayer.asmr.AsmrLanguageEdition
import com.nanahoshi.audioplayer.asmr.AsmrNode
import com.nanahoshi.audioplayer.asmr.AsmrWork
import com.nanahoshi.audioplayer.asmr.CatalogLookup
import com.nanahoshi.audioplayer.asmr.WorkFacts
import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.FolderEntity
import com.nanahoshi.audioplayer.dlsite.DlsiteLanguageEdition
import com.nanahoshi.audioplayer.dlsite.DlsiteShowcase
import com.nanahoshi.audioplayer.dlsite.DlsiteTranslationInfo
import com.nanahoshi.audioplayer.dlsite.DlsiteTranslatorEdition
import com.nanahoshi.audioplayer.dlsite.PlayEntry
import com.nanahoshi.audioplayer.dlsite.RemotePlayable
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.ui.library.WorkFolderRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class OnlineWorkProgressiveTest {
    private fun sampleAsmrWork(id: String = "RJ01234567") = AsmrWork(
        id = 1234567L,
        sourceId = id,
        title = "ASMR $id",
        circle = "Circle",
        vas = listOf("VA"),
        tags = listOf("Tag"),
        release = "2025-01-01",
        coverUrl = "https://asmr.example/$id.jpg",
        nodes = listOf(AsmrNode("track.mp3", "audio", emptyList(), "https://cdn.example/track.mp3", 10_000L, "h1")),
    )

    private fun sampleShowcase(id: String = "RJ01234567", siteId: String = "home") = DlsiteShowcase(
        workno = id,
        title = "DLsite $id",
        circle = "DL Circle",
        vas = listOf("DL VA"),
        tags = listOf("DL Tag"),
        release = "2025-01-01",
        coverUrl = "https://dl.example/$id.jpg",
        siteId = siteId,
        gallery = listOf("https://dl.example/$id-1.jpg"),
        trials = listOf(RemotePlayable("trial.mp3", null, null, "https://chobit.example/t.mp3", TrackSource.DLSITE, "https://chobit.example/")),
    )

    private fun samplePlayEntry(id: String = "RJ01234567") = PlayEntry(
        title = "01.mp3",
        children = emptyList(),
        audio = RemotePlayable("01.mp3", "DL Circle", null, "https://play.example/$id/01.mp3", TrackSource.DLSITE, "https://play.dlsite.com/", workno = id, fileKey = "01.mp3"),
        preview = null,
    )

    @Test
    fun sameWorkReloadsAndClearsAccountStateAfterLogoutOrSwitch() {
        for (loadInFlight in listOf(false, true)) {
            val work = sampleAsmrWork()
            val state = OnlineWorkProgressiveState()
            fun load(generation: Long): Long? =
                state.beginLoad(work.sourceId, null, generation, force = false, loadInFlight = loadInFlight)

            assertEquals(1L, load(1L))
            if (!loadInFlight) state.facts = work.facts()
            state.purchased = true
            state.showPlay = true
            state.playRoot = listOf(samplePlayEntry())
            state.translatorOptions = listOf(
                WorkTranslatorOption("RJ01741000", "Translator", isCurrent = true, purchased = true, inAsmrDb = false),
            )
            state.languageOptions = listOf(
                WorkLanguageOption(work.sourceId, "JPN", "Japanese", isCurrent = true, inAsmrDb = true, purchased = true),
            )
            assertNull(load(1L))
            assertTrue(state.purchased)

            // Both logout and a successful account switch advance the committed generation.
            assertEquals(2L, load(2L))
            assertNull(state.facts)
            assertFalse(state.purchased)
            assertFalse(state.showPlay)
            assertTrue(state.playRoot.isEmpty())
            assertTrue(state.translatorOptions.isEmpty())
            assertTrue(state.languageOptions.isEmpty())
        }
    }

    @Test
    fun showcaseIntroEnrichesAsmrFactsAndBackfillsOnlyTheLinkedLibraryFolder() = runBlocking {
        val work = sampleAsmrWork()
        val showcase = sampleShowcase().copy(shortIntro = "Store short")
        val original = FolderEntity(id = 12L, name = "Original files", position = 0)
        val mismatched = original.copy(asmrSourceId = "RJ07654321")
        val library = FolderEntity(id = 34L, name = "Linked library work", position = 1, asmrSourceId = work.sourceId)
        for (folders in listOf(listOf(original), listOf(mismatched), listOf(mismatched, library))) {
            val link = resolveWorkLibraryLink(work.sourceId, folders, original.id)
            val state = OnlineWorkProgressiveState().apply { resetForLoad(1L) }
            val calls = mutableListOf<Triple<Long, String, WorkFacts>>()

            runProgressiveWorkLoad(
                state = state,
                playTreeLoader = SingleFlightPlayTreeLoader(this),
                revision = 1L,
                initialSourceRevision = state.sourceRevision,
                sourceId = work.sourceId,
                existingCoverUri = null,
                localFacts = work.facts().copy(shortIntro = "Local short", fullIntro = "Local full"),
                currentOriginalRootId = { link.originalRootId },
                currentLocalRootId = { link.localRootId },
                isUsingLibrary = { false },
                currentJaPosts = { emptyList() },
                currentJaArticle = { null },
                fetchAsmr = { work },
                fetchShowcase = { showcase },
                checkPurchased = { false },
                fetchPlayTree = { _, _, _ -> emptyList() },
                hasSavedAsmr = { false },
                onShowOriginalLibrary = {},
                onShowLibrary = {},
                onClearLibrary = {},
                onPublishPlay = {},
                onPublishNodes = {},
                onFallbackFileSource = {},
                onSelectJapaneseAsmr = {},
                onRefreshDownloads = {},
                onAsmrError = { throw AssertionError(it) },
                onPlayTreeError = { throw AssertionError(it) },
                notFoundMessage = { "not found" },
                currentLibraryFolderId = { link.libraryFolderId },
                onBackfillWorkMeta = { folderId, workno, facts ->
                    calls.add(Triple(folderId, workno, facts))
                    error("Fixture writeback failure")
                },
            )

            val expected = if (library in folders) listOf(Triple(library.id, work.sourceId, showcase.facts())) else emptyList()
            assertEquals(expected, calls)
            assertEquals(work, state.work)
            assertEquals(work.facts().copy(shortIntro = "Store short", fullIntro = "Local full"), state.facts)
            assertNull(state.error)
        }
    }

    @Test
    fun resetForLoadClearsStaleRouteFields() {
        val state = OnlineWorkProgressiveState().apply {
            work = sampleAsmrWork("RJ111")
            facts = WorkFacts("Old", "C", emptyList(), emptyList(), "", "RJ111")
            coverUrl = "https://old.example/cover.jpg"
            purchased = true
            asmrMissing = true
            dlsiteSiteRaw = "girls"
            gallery = listOf("https://old.example/1.jpg")
            trials = listOf(RemotePlayable("old", null, null, "https://old.example/t.mp3", TrackSource.DLSITE, ""))
            fileType = "WAV"
            fileTypeSpecial = "MP3"
            contentsFileSizeBytes = 2048L
            shortIntro = "short"
            fullIntro = "full"
            isAnnounce = true
            isTranslationParent = true
            autoRedirectWorkno = "RJ222"
            languageOptions = listOf(WorkLanguageOption("RJ111", "JPN", "日语", isCurrent = true, inAsmrDb = true, purchased = true))
            translatorOptions = listOf(WorkTranslatorOption("RJ222", "Maker", isCurrent = false, purchased = true))
            showPlay = true
            fileSource = WorkFileSource.PLAY
            playRoot = listOf(samplePlayEntry("RJ111"))
            error = "old error"
            busy = false
        }

        state.resetForLoad(revision = 2L)

        assertEquals(2L, state.loadRevision)
        assertNull(state.work)
        assertNull(state.facts)
        assertNull(state.coverUrl)
        assertFalse(state.purchased)
        assertFalse(state.asmrMissing)
        assertNull(state.dlsiteSiteRaw)
        assertEquals("maniax", state.dlsiteSite)
        assertTrue(state.gallery.isEmpty())
        assertTrue(state.trials.isEmpty())
        assertEquals("", state.fileType)
        assertEquals("", state.fileTypeSpecial)
        assertEquals(0L, state.contentsFileSizeBytes)
        assertEquals("", state.shortIntro)
        assertEquals("", state.fullIntro)
        assertFalse(state.isAnnounce)
        assertFalse(state.isTranslationParent)
        assertNull(state.autoRedirectWorkno)
        assertTrue(state.languageOptions.isEmpty())
        assertTrue(state.translatorOptions.isEmpty())
        assertFalse(state.showPlay)
        assertEquals(WorkFileSource.ASMR, state.fileSource)
        assertTrue(state.playRoot.isEmpty())
        assertNull(state.error)
        assertTrue(state.busy)
    }

    @Test
    fun slowAsmrDoesNotBlockDlsiteAndFailureDoesNotClobberLoadedDlsiteContent() = runBlocking {
        val state = OnlineWorkProgressiveState()
        val loader = SingleFlightPlayTreeLoader(this)
        val asmrGate = CompletableDeferred<AsmrWork>()
        val asmrErrors = mutableListOf<Exception>()
        var publishPlayCount = 0

        state.resetForLoad(1L)
        val job = launch {
            try {
                runProgressiveWorkLoad(
                    state = state,
                    playTreeLoader = loader,
                    revision = 1L,
                    initialSourceRevision = state.sourceRevision,
                    sourceId = "RJ01234567",
                    existingCoverUri = null,
                    localFacts = null,
                    currentOriginalRootId = { null },
                    currentLocalRootId = { null },
                    isUsingLibrary = { false },
                    currentJaPosts = { emptyList() },
                    currentJaArticle = { null },
                    fetchAsmr = { asmrGate.await() },
                    fetchShowcase = { sampleShowcase(siteId = "home") },
                    checkPurchased = { true },
                    fetchPlayTree = { id, _, _ -> listOf(samplePlayEntry(id)) },
                    hasSavedAsmr = { false },
                    onShowOriginalLibrary = {},
                    onShowLibrary = {},
                    onClearLibrary = {},
                    onPublishPlay = { publishPlayCount++ },
                    onPublishNodes = {},
                    onFallbackFileSource = {},
                    onSelectJapaneseAsmr = {},
                    onRefreshDownloads = {},
                    onAsmrError = { asmrErrors += it },
                    onPlayTreeError = {},
                    notFoundMessage = { "not found" },
                )
            } finally {
                state.busy = false
            }
        }
        repeat(6) { yield() }

        // Before ASMR responds, DLsite showcase, ownership, and play tree are already published.
        assertEquals("DLsite RJ01234567", state.facts?.title)
        assertEquals("home", state.dlsiteSite)
        assertEquals("https://dl.example/RJ01234567.jpg", state.coverUrl)
        assertEquals(1, state.gallery.size)
        assertEquals(1, state.trials.size)
        assertTrue(state.purchased)
        assertEquals(WorkFileSource.PLAY, state.fileSource)
        assertTrue(state.showPlay)
        assertEquals(1, state.playRoot.size)
        assertEquals(1, publishPlayCount)
        assertNull(state.error)

        // Now ASMR times out / fails: DLsite content remains intact with no blocking error.
        asmrGate.completeExceptionally(AsmrException(TextRef.Res(R.string.asmr_error_connection)))
        job.join()

        assertFalse(state.busy)
        assertFalse(state.asmrMissing)
        assertEquals(1, asmrErrors.size)
        assertEquals("DLsite RJ01234567", state.facts?.title)
        assertTrue(state.showPlay)
        assertNull(state.error)
    }

    @Test
    fun lateDlsiteCompletionKeepsTheImportedAsmrSubfolderOpen() = runBlocking {
        val work = sampleAsmrWork()
        val state = OnlineWorkProgressiveState().apply { resetForLoad(1L) }
        val dlsiteGate = CompletableDeferred<DlsiteShowcase>()
        val libraryOpened = CompletableDeferred<Unit>()
        val rootId = 12L
        var request: WorkFolderRequest? = null

        val job = launch {
            runProgressiveWorkLoad(
                state = state,
                playTreeLoader = SingleFlightPlayTreeLoader(this),
                revision = 1L,
                initialSourceRevision = state.sourceRevision,
                sourceId = work.sourceId,
                existingCoverUri = null,
                localFacts = null,
                currentOriginalRootId = { null },
                currentLocalRootId = { rootId },
                isUsingLibrary = { request != null },
                currentLibraryRequest = { request },
                currentJaPosts = { emptyList() },
                currentJaArticle = { null },
                fetchAsmr = { work },
                fetchShowcase = { dlsiteGate.await() },
                checkPurchased = { false },
                fetchPlayTree = { _, _, _ -> error("Unexpected Play file request") },
                hasSavedAsmr = { true },
                onShowOriginalLibrary = {},
                onShowLibrary = { id ->
                    request = WorkFolderRequest(listOf(id), TrackSource.ASMR)
                    libraryOpened.complete(Unit)
                },
                onClearLibrary = { request = null },
                onPublishPlay = {},
                onPublishNodes = {},
                onFallbackFileSource = {},
                onSelectJapaneseAsmr = {},
                onRefreshDownloads = {},
                onAsmrError = {},
                onPlayTreeError = {},
                notFoundMessage = { "not found" },
            )
        }
        withTimeout(5_000) { libraryOpened.await() }
        assertEquals(listOf(rootId), request?.pathIds)
        val subfolder = WorkFolderRequest(listOf(rootId, 34L), TrackSource.ASMR)
        request = subfolder

        dlsiteGate.complete(sampleShowcase())
        withTimeout(5_000) { job.join() }

        assertTrue(request === subfolder)
        assertEquals("home", state.dlsiteSite)
    }

    @Test
    fun singleFlightPlayTreeDeduplicatesConcurrentCallsEvenAcrossDifferentCaseOrPadding() = runBlocking {
        val loader = SingleFlightPlayTreeLoader(this)
        val calls = AtomicInteger(0)
        val gate = CompletableDeferred<List<PlayEntry>>()

        val first = async(start = CoroutineStart.UNDISPATCHED) {
            loader.load(1L, "RJ01234567") {
                calls.incrementAndGet()
                gate.await()
            }
        }
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            loader.load(1L, "rj1234567") {
                calls.incrementAndGet()
                emptyList()
            }
        }

        gate.complete(listOf(samplePlayEntry()))
        val r1 = first.await().getOrThrow()
        val r2 = second.await().getOrThrow()

        assertEquals(1, calls.get())
        assertEquals(1, r1.size)
        assertEquals(r1, r2)
    }

    @Test
    fun manualTabSwitchPreventsLateAutomaticOverrideWhileLoadRevisionBlocksStaleRoutes() = runBlocking {
        val state = OnlineWorkProgressiveState()
        val loader = SingleFlightPlayTreeLoader(this)
        val asmrGate = CompletableDeferred<AsmrWork>()
        val playGate = CompletableDeferred<List<PlayEntry>>()
        var publishedNodes = 0

        state.resetForLoad(1L)
        val firstLoad = launch {
            runProgressiveWorkLoad(
                state = state,
                playTreeLoader = loader,
                revision = 1L,
                initialSourceRevision = state.sourceRevision,
                sourceId = "RJ01234567",
                existingCoverUri = null,
                localFacts = null,
                currentOriginalRootId = { null },
                currentLocalRootId = { null },
                isUsingLibrary = { false },
                currentJaPosts = { emptyList() },
                currentJaArticle = { null },
                fetchAsmr = { asmrGate.await() },
                fetchShowcase = { sampleShowcase() },
                checkPurchased = { true },
                fetchPlayTree = { _, _, _ -> playGate.await() },
                hasSavedAsmr = { false },
                onShowOriginalLibrary = {},
                onShowLibrary = {},
                onClearLibrary = {},
                onPublishPlay = {},
                onPublishNodes = { publishedNodes++ },
                onFallbackFileSource = {},
                onSelectJapaneseAsmr = {},
                onRefreshDownloads = {},
                onAsmrError = {},
                onPlayTreeError = {},
                notFoundMessage = { "not found" },
            )
        }
        repeat(6) { yield() }

        // User manually switches to ASMR tab while playTree and ASMR are still loading.
        state.sourceRevision += 1
        state.fileSource = WorkFileSource.ASMR

        playGate.complete(listOf(samplePlayEntry()))
        repeat(4) { yield() }
        // playRoot updates for loadRevision == 1, but manual fileSource == ASMR is preserved!
        assertEquals(1, state.playRoot.size)
        assertEquals(WorkFileSource.ASMR, state.fileSource)
        assertFalse(state.showPlay)

        asmrGate.complete(sampleAsmrWork())
        firstLoad.join()
        assertEquals(WorkFileSource.ASMR, state.fileSource)
        assertTrue(publishedNodes > 0)

        // Starting a new load increments loadRevision and prevents stale responses from writing.
        val staleAsmr = CompletableDeferred<AsmrWork>()
        state.resetForLoad(2L)
        val staleJob = launch(start = CoroutineStart.UNDISPATCHED) {
            runProgressiveWorkLoad(
                state = state,
                playTreeLoader = loader,
                revision = 2L,
                initialSourceRevision = state.sourceRevision,
                sourceId = "RJ09999999",
                existingCoverUri = null,
                localFacts = null,
                currentOriginalRootId = { null },
                currentLocalRootId = { null },
                isUsingLibrary = { false },
                currentJaPosts = { emptyList() },
                currentJaArticle = { null },
                fetchAsmr = { staleAsmr.await() },
                fetchShowcase = { throw IllegalStateException("offline") },
                checkPurchased = { false },
                fetchPlayTree = { _, _, _ -> emptyList() },
                hasSavedAsmr = { false },
                onShowOriginalLibrary = {},
                onShowLibrary = {},
                onClearLibrary = {},
                onPublishPlay = {},
                onPublishNodes = {},
                onFallbackFileSource = {},
                onSelectJapaneseAsmr = {},
                onRefreshDownloads = {},
                onAsmrError = {},
                onPlayTreeError = {},
                notFoundMessage = { "not found" },
            )
        }
        state.resetForLoad(3L)
        staleAsmr.complete(sampleAsmrWork("RJ09999999"))
        staleJob.join()
        assertNull(state.work)
        assertNull(state.facts)
    }

    @Test
    fun formatWorkFileSummaryOmitsZeroByteSize() {
        assertEquals("WAV · 1.00 GiB", formatWorkFileSummary("WAV", "", 1024L * 1024L * 1024L))
        assertEquals("MP3", formatWorkFileSummary("MP3", "", 0L))
        assertEquals("FLAC", formatWorkFileSummary("", "FLAC", -1L))
        assertEquals("", formatWorkFileSummary("", "", 0L))
    }

    @Test
    fun mergeWorkLanguageEditionsFiltersUnconfirmedAsmrPlaceholdersAndHighlightsParentFromTranslatorChild() {
        val merged = mergeWorkLanguageEditions(
            currentWorkno = "RJ01741000",
            dlsiteEditions = listOf(
                DlsiteLanguageEdition("RJ01626280", "JPN", "日语"),
                DlsiteLanguageEdition("RJ01701070", "CHI_HANT", "繁体中文"),
            ),
            asmrEditions = listOf(
                AsmrLanguageEdition("RJ01626280", "JPN", "日本語", inDb = true),
                AsmrLanguageEdition("RJ01701068", "CHI_HANS", "簡体中文", inDb = false),
            ),
            translationInfo = DlsiteTranslationInfo(
                isChild = true,
                originalWorkno = "RJ01626280",
                parentWorkno = "RJ01701070",
                lang = "CHI_HANT",
            ),
            currentPurchased = true,
            cachedPurchased = { id -> id == "RJ01741000" },
        )

        assertEquals(listOf("RJ01626280", "RJ01701070"), merged.map { it.workno })
        val jpn = merged[0]
        assertFalse(jpn.isCurrent)
        assertTrue(jpn.inAsmrDb)
        assertFalse(jpn.purchased)

        val hantParent = merged[1]
        assertTrue(hantParent.isCurrent)
        assertTrue(hantParent.purchased)
    }

    @Test
    fun mergeWorkLanguageEditionsShowsSingleConfirmedAlternativeFromAsmrDb() {
        val merged = mergeWorkLanguageEditions(
            currentWorkno = "RJ01626280",
            dlsiteEditions = emptyList(),
            asmrEditions = listOf(
                AsmrLanguageEdition("RJ01701070", "CHI_HANT", "繁体中文", inDb = true),
                AsmrLanguageEdition("RJ01701068", "CHI_HANS", "简体中文", inDb = false),
            ),
            translationInfo = null,
        )

        assertEquals(1, merged.size)
        assertEquals("RJ01701070", merged.single().workno)
        assertFalse(merged.single().isCurrent)
        assertTrue(shouldShowLanguageEditions(merged, emptyList()))
    }

    @Test
    fun parentWorkLoadIdentifiesPurchasedTranslatorChildrenAndIntroFields() = runBlocking {
        val state = OnlineWorkProgressiveState()
        val loader = SingleFlightPlayTreeLoader(this)
        state.resetForLoad(1L)

        runProgressiveWorkLoad(
            state = state,
            playTreeLoader = loader,
            revision = 1L,
            initialSourceRevision = state.sourceRevision,
            sourceId = "RJ01701070",
            existingCoverUri = null,
            localFacts = null,
            currentOriginalRootId = { null },
            currentLocalRootId = { null },
            isUsingLibrary = { false },
            currentJaPosts = { emptyList() },
            currentJaArticle = { null },
            hasExplicitJaPost = true,
            fetchAsmr = { throw AsmrException(TextRef.Res(R.string.asmr_error_work_missing), AsmrErrorKind.NOT_FOUND) },
            fetchShowcase = {
                sampleShowcase("RJ01701070").copy(
                    fileType = "WAV",
                    contentsFileSizeBytes = 0L,
                    shortIntro = "短简介",
                    fullIntro = "完整简介",
                    isAnnounce = true,
                    languageEditions = listOf(
                        DlsiteLanguageEdition("RJ01626280", "JPN", "日语"),
                        DlsiteLanguageEdition("RJ01701070", "CHI_HANT", "繁体中文"),
                    ),
                    translators = listOf(
                        DlsiteTranslatorEdition("RJ01741000", "文森", "CHI_HANT"),
                        DlsiteTranslatorEdition("RJ01733509", "另一译者", "CHI_HANT"),
                    ),
                    translationInfo = DlsiteTranslationInfo(
                        isParent = true,
                        originalWorkno = "RJ01626280",
                        childWorknos = listOf("RJ01741000", "RJ01733509"),
                        lang = "CHI_HANT",
                    ),
                )
            },
            checkPurchased = { id -> id == "RJ01741000" },
            cachedPurchased = { id -> id == "RJ01741000" },
            fetchPlayTree = { _, _, _ -> emptyList() },
            hasSavedAsmr = { false },
            onShowOriginalLibrary = {},
            onShowLibrary = {},
            onClearLibrary = {},
            onPublishPlay = {},
            onPublishNodes = {},
            onFallbackFileSource = {},
            onSelectJapaneseAsmr = {},
            onRefreshDownloads = {},
            onAsmrError = {},
            onPlayTreeError = {},
            notFoundMessage = { "not found" },
        )

        assertFalse(state.purchased)
        assertTrue(state.isAnnounce)
        assertEquals("短简介", state.shortIntro)
        assertEquals("完整简介", state.fullIntro)
        assertEquals("WAV", formatWorkFileSummary(state.fileType, state.fileTypeSpecial, state.contentsFileSizeBytes))
        assertEquals(2, state.translatorOptions.size)
        assertTrue(state.translatorOptions.first { it.workno == "RJ01741000" }.purchased)
        assertFalse(state.translatorOptions.first { it.workno == "RJ01733509" }.purchased)
        assertTrue(state.languageOptions.first { it.workno == "RJ01701070" }.purchased)
    }

    @Test
    fun pickDefaultTranslatorOptionOrdersByPurchasedThenInAsmrDbThenDlCount() {
        assertNull(pickDefaultTranslatorOption(emptyList()))
        val a = WorkTranslatorOption("RJ1", "A", isCurrent = false, purchased = false, inAsmrDb = false, dlCount = 5000)
        val b = WorkTranslatorOption("RJ2", "B", isCurrent = false, purchased = false, inAsmrDb = true, dlCount = 10)
        val c = WorkTranslatorOption("RJ3", "C", isCurrent = false, purchased = true, inAsmrDb = false, dlCount = 1)
        val d = WorkTranslatorOption("RJ4", "D", isCurrent = false, purchased = false, inAsmrDb = false, dlCount = 9999)
        assertEquals("RJ3", pickDefaultTranslatorOption(listOf(a, b, c, d))?.workno)
        assertEquals("RJ2", pickDefaultTranslatorOption(listOf(a, b, d))?.workno)
        assertEquals("RJ4", pickDefaultTranslatorOption(listOf(a, d))?.workno)
    }

    @Test
    fun mergeWorkLanguageEditionsCorrelatesChildByNormalizedLangWithoutDuplicateChips() {
        val merged = mergeWorkLanguageEditions(
            currentWorkno = "RJ01671143",
            dlsiteEditions = listOf(
                DlsiteLanguageEdition("RJ01671143", "JPN", "日语"),
                DlsiteLanguageEdition("RJ01683350", "CHI_HANS", "简体中文"),
                DlsiteLanguageEdition("RJ01683352", "CHI_HANT", "繁体中文"),
            ),
            asmrEditions = listOf(
                AsmrLanguageEdition("RJ01683351", "CHI_HANS", "简体中文", inDb = true),
                AsmrLanguageEdition("RJ01683353", "CHI_HANT", "繁體中文", inDb = true),
            ),
            translationInfo = DlsiteTranslationInfo(isOriginal = true),
            isAsmrCurrentInDb = true,
        )
        assertEquals(listOf("RJ01671143", "RJ01683350", "RJ01683352"), merged.map { it.workno })
        assertTrue(merged.all { it.inAsmrDb })

        val childView = mergeWorkLanguageEditions(
            currentWorkno = "RJ01089296",
            dlsiteEditions = listOf(
                DlsiteLanguageEdition("RJ01076373", "JPN", "日语"),
                DlsiteLanguageEdition("RJ01089295", "CHI_HANS", "简体中文"),
            ),
            asmrEditions = emptyList(),
            translationInfo = DlsiteTranslationInfo(isChild = true, parentWorkno = "RJ01089295", originalWorkno = "RJ01076373", lang = "CHI_HANS"),
            translatorOptions = listOf(
                WorkTranslatorOption("RJ01089296", "T1", isCurrent = true, purchased = false, inAsmrDb = false),
                WorkTranslatorOption("RJ01094726", "T2", isCurrent = false, purchased = true, inAsmrDb = true),
            ),
            isAsmrCurrentInDb = false,
            currentPurchased = false,
        )
        val scOption = childView.first { it.workno == "RJ01089295" }
        assertTrue(scOption.isCurrent)
        assertTrue(scOption.purchased)
        assertTrue(scOption.inAsmrDb)
    }

    @Test
    fun parentWithSoleTranslatorAutoRedirectsWithoutLookupOrAsmrWait() = runBlocking {
        val state = OnlineWorkProgressiveState()
        val loader = SingleFlightPlayTreeLoader(this)
        state.resetForLoad(1L)
        var lookupCalls = 0
        var asmrCancelled = false
        val asmrGate = CompletableDeferred<AsmrWork>()

        runProgressiveWorkLoad(
            state = state,
            playTreeLoader = loader,
            revision = 1L,
            initialSourceRevision = state.sourceRevision,
            sourceId = "RJ01701070",
            existingCoverUri = null,
            localFacts = null,
            currentOriginalRootId = { null },
            currentLocalRootId = { null },
            isUsingLibrary = { false },
            currentJaPosts = { emptyList() },
            currentJaArticle = { null },
            fetchAsmr = {
                try {
                    asmrGate.await()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    asmrCancelled = true
                    throw cancelled
                }
            },
            fetchShowcase = {
                sampleShowcase("RJ01701070").copy(
                    translators = listOf(DlsiteTranslatorEdition("RJ01741000", "文森", "CHI_HANT", dlCount = 200)),
                    translationInfo = DlsiteTranslationInfo(isParent = true, originalWorkno = "RJ01626280", lang = "CHI_HANT"),
                )
            },
            checkPurchased = { false },
            lookupAsmrCatalog = {
                lookupCalls++
                CatalogLookup.Missing
            },
            fetchPlayTree = { _, _, _ -> emptyList() },
            hasSavedAsmr = { false },
            onShowOriginalLibrary = {},
            onShowLibrary = {},
            onClearLibrary = {},
            onPublishPlay = {},
            onPublishNodes = {},
            onFallbackFileSource = {},
            onSelectJapaneseAsmr = {},
            onRefreshDownloads = {},
            onAsmrError = {},
            onPlayTreeError = {},
            notFoundMessage = { "not found" },
        )

        assertEquals("RJ01741000", state.autoRedirectWorkno)
        assertTrue(state.isTranslationParent)
        assertNull(state.facts)
        assertEquals(0, lookupCalls)
        assertTrue(asmrCancelled)
    }

    @Test
    fun multiTranslatorParentRedirectsByPriorityAndChildKeepsSiblingsAndZeroTranslatorParentStays(): Unit = runBlocking {
        // 1. Multi-translator parent picks inAsmrDb > highest dlCount when unpurchased.
        run {
            val state = OnlineWorkProgressiveState()
            val loader = SingleFlightPlayTreeLoader(this)
            state.resetForLoad(1L)
            runProgressiveWorkLoad(
                state = state,
                playTreeLoader = loader,
                revision = 1L,
                initialSourceRevision = state.sourceRevision,
                sourceId = "RJ01089295",
                existingCoverUri = null,
                localFacts = null,
                currentOriginalRootId = { null },
                currentLocalRootId = { null },
                isUsingLibrary = { false },
                currentJaPosts = { emptyList() },
                currentJaArticle = { null },
                fetchAsmr = { throw AsmrException(TextRef.Res(R.string.asmr_error_work_missing), AsmrErrorKind.NOT_FOUND) },
                fetchShowcase = {
                    sampleShowcase("RJ01089295").copy(
                        translators = listOf(
                            DlsiteTranslatorEdition("RJ01089296", "T1", "CHI_HANS", dlCount = 5000),
                            DlsiteTranslatorEdition("RJ01094726", "T2", "CHI_HANS", dlCount = 300),
                        ),
                        translationInfo = DlsiteTranslationInfo(isParent = true, originalWorkno = "RJ01076373", lang = "CHI_HANS"),
                    )
                },
                checkPurchased = { false },
                lookupAsmrCatalog = { id ->
                    if (id == "RJ01094726") {
                        CatalogLookup.Found(com.nanahoshi.audioplayer.asmr.AsmrCatalogItem(1L, id, "T2", "", emptyList(), emptyList(), "", null))
                    } else CatalogLookup.Missing
                },
                fetchPlayTree = { _, _, _ -> emptyList() },
                hasSavedAsmr = { false },
                onShowOriginalLibrary = {},
                onShowLibrary = {},
                onClearLibrary = {},
                onPublishPlay = {},
                onPublishNodes = {},
                onFallbackFileSource = {},
                onSelectJapaneseAsmr = {},
                onRefreshDownloads = {},
                onAsmrError = {},
                onPlayTreeError = {},
                notFoundMessage = { "not found" },
            )
            assertEquals("RJ01094726", state.autoRedirectWorkno)
        }

        // 2. Parent with 0 on-sale translators stays and sets isTranslationParent = true.
        run {
            val state = OnlineWorkProgressiveState()
            val loader = SingleFlightPlayTreeLoader(this)
            state.resetForLoad(1L)
            runProgressiveWorkLoad(
                state = state,
                playTreeLoader = loader,
                revision = 1L,
                initialSourceRevision = state.sourceRevision,
                sourceId = "RJ01701070",
                existingCoverUri = null,
                localFacts = null,
                currentOriginalRootId = { null },
                currentLocalRootId = { null },
                isUsingLibrary = { false },
                currentJaPosts = { emptyList() },
                currentJaArticle = { null },
                fetchAsmr = { throw AsmrException(TextRef.Res(R.string.asmr_error_work_missing), AsmrErrorKind.NOT_FOUND) },
                fetchShowcase = {
                    sampleShowcase("RJ01701070").copy(
                        translators = emptyList(),
                        translationInfo = DlsiteTranslationInfo(isParent = true, originalWorkno = "RJ01626280", lang = "CHI_HANT"),
                    )
                },
                checkPurchased = { false },
                fetchPlayTree = { _, _, _ -> emptyList() },
                hasSavedAsmr = { false },
                onShowOriginalLibrary = {},
                onShowLibrary = {},
                onClearLibrary = {},
                onPublishPlay = {},
                onPublishNodes = {},
                onFallbackFileSource = {},
                onSelectJapaneseAsmr = {},
                onRefreshDownloads = {},
                onAsmrError = {},
                onPlayTreeError = {},
                notFoundMessage = { "not found" },
            )
            assertNull(state.autoRedirectWorkno)
            assertTrue(state.isTranslationParent)
            assertEquals("DLsite RJ01701070", state.facts?.title)
        }

        // 3. Translator child stays on child, retains sibling translators, and marks inAsmrDb.
        run {
            val state = OnlineWorkProgressiveState()
            val loader = SingleFlightPlayTreeLoader(this)
            state.resetForLoad(1L)
            runProgressiveWorkLoad(
                state = state,
                playTreeLoader = loader,
                revision = 1L,
                initialSourceRevision = state.sourceRevision,
                sourceId = "RJ01089296",
                existingCoverUri = null,
                localFacts = null,
                currentOriginalRootId = { null },
                currentLocalRootId = { null },
                isUsingLibrary = { false },
                currentJaPosts = { emptyList() },
                currentJaArticle = { null },
                fetchAsmr = { throw AsmrException(TextRef.Res(R.string.asmr_error_work_missing), AsmrErrorKind.NOT_FOUND) },
                fetchShowcase = {
                    sampleShowcase("RJ01089296").copy(
                        translators = listOf(
                            DlsiteTranslatorEdition("RJ01089296", "T1", "CHI_HANS", dlCount = 346),
                            DlsiteTranslatorEdition("RJ01094726", "T2", "CHI_HANS", dlCount = 24831),
                        ),
                        translationInfo = DlsiteTranslationInfo(
                            isChild = true, parentWorkno = "RJ01089295", originalWorkno = "RJ01076373", lang = "CHI_HANS",
                        ),
                    )
                },
                checkPurchased = { false },
                cachedPurchased = { id -> id == "RJ01094726" },
                lookupAsmrCatalog = { id ->
                    if (id == "RJ01094726") {
                        CatalogLookup.Found(com.nanahoshi.audioplayer.asmr.AsmrCatalogItem(2L, id, "T2", "", emptyList(), emptyList(), "", null))
                    } else CatalogLookup.Missing
                },
                fetchPlayTree = { _, _, _ -> emptyList() },
                hasSavedAsmr = { false },
                onShowOriginalLibrary = {},
                onShowLibrary = {},
                onClearLibrary = {},
                onPublishPlay = {},
                onPublishNodes = {},
                onFallbackFileSource = {},
                onSelectJapaneseAsmr = {},
                onRefreshDownloads = {},
                onAsmrError = {},
                onPlayTreeError = {},
                notFoundMessage = { "not found" },
            )
            assertNull(state.autoRedirectWorkno)
            assertFalse(state.isTranslationParent)
            val t1 = state.translatorOptions.first { it.workno == "RJ01089296" }
            val t2 = state.translatorOptions.first { it.workno == "RJ01094726" }
            assertTrue(t1.isCurrent)
            assertFalse(t1.inAsmrDb)
            assertTrue(t2.purchased)
            assertTrue(t2.inAsmrDb)
        }
    }
}
