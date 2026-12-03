package com.nanahoshi.audioplayer.japaneseasmr

import com.nanahoshi.audioplayer.data.TrackSource
import com.nanahoshi.audioplayer.data.db.QueuedTrack
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JapaneseAsmrParseTest {
    @Test
    fun parseJaArticleCapturesReadyEmptyAndNullSnapshots() {
        val readyHtml = """
            <h1 class="page-title">Title</h1>
            <div class="entry-content"><p>RJ Code: RJ01258546</p></div>
            <div class="cleanPlayer"><audio title="Track 1" descr="desc" src="https://files.example/a.mp3"></audio></div>
            <table id="plyr-chapter-playlist">
              <tr><td class="chapter_list start_time"><a data-value="10">0:10</a></td><td class="chapter_list chapter_title">Second</td></tr>
              <tr><td class="chapter_list start_time"><a data-value="0">0:00</a></td><td class="chapter_list chapter_title">First</td></tr>
            </table>
        """.trimIndent()
        val ready = parseJaArticle(readyHtml, "135575")
        assertEquals(
            JaWorkChapterSnapshot(
                JaChapterState.READY,
                listOf(JaChapter(0L, "First"), JaChapter(10_000L, "Second")),
                ready.media.single().key,
            ),
            ready.workChapters,
        )

        val emptyHtml = """
            <h1 class="page-title">Title</h1>
            <div class="entry-content"><p>RJ Code: RJ01258546</p></div>
            <div class="cleanPlayer"><audio src="https://files.example/a.mp3"></audio></div>
        """.trimIndent()
        assertEquals(
            JaWorkChapterSnapshot(JaChapterState.EMPTY, emptyList(), null),
            parseJaArticle(emptyHtml, "135575").workChapters,
        )

        val multiHtml = """
            <h1 class="page-title">Title</h1>
            <div class="entry-content"><p>RJ Code: RJ01258546</p></div>
            <div class="cleanPlayer">
              <audio src="https://files.example/a.mp3"></audio>
              <audio src="https://files.example/b.mp3"></audio>
            </div>
            <table id="plyr-chapter-playlist">
              <tr><td class="chapter_list start_time"><a data-value="0">0:00</a></td><td class="chapter_list chapter_title">Ignored</td></tr>
            </table>
        """.trimIndent()
        val multi = parseJaArticle(multiHtml, "135575")
        assertEquals(JaWorkChapterSnapshot(JaChapterState.EMPTY, emptyList(), null), multi.workChapters)
        assertTrue(multi.media.all { it.chapters?.isEmpty() == true })

        val incompleteHtml = """
            <h1 class="page-title">Title</h1>
            <div class="entry-content"><p>RJ Code: RJ01258546</p></div>
            <div class="cleanPlayer">
              <audio src="https://files.example/a.mp3"></audio>
              <audio></audio>
            </div>
            <table id="plyr-chapter-playlist">
              <tr><td class="chapter_list start_time"><a data-value="0">0:00</a></td><td class="chapter_list chapter_title">KeepOld</td></tr>
            </table>
        """.trimIndent()
        assertNull(parseJaArticle(incompleteHtml, "135575").workChapters)
    }

    @Test
    fun legacyPageFallsBackToBasicChapterPlaylistWithDedupAndSort() {
        val legacyWithBasic = """
            <h1 class="page-title">Legacy</h1>
            <div class="entry-content"><p>RJ Code: RJ01258546</p></div>
            <ul id="basic-playlist"><li><a data-url="https://files.example/old.mp3">1</a></li></ul>
            <table id="plyr-chapter-playlist"></table>
            <table id="basic-chapter-playlist">
              <tr><th>Header</th></tr>
              <tr><td class="chapter_list start_time"><a data-value="120">2:00</a></td><td class="chapter_list chapter_title">Later</td></tr>
              <tr><td class="chapter_list start_time"><a data-value="0">0:00</a></td><td class="chapter_list chapter_title">Intro</td></tr>
              <tr><td class="chapter_list start_time"><a data-value="0">0:00</a></td><td class="chapter_list chapter_title">DuplicateStart</td></tr>
            </table>
        """.trimIndent()
        val parsed = parseJaArticle(legacyWithBasic, "606", allowLegacy = true)
        assertEquals(
            JaWorkChapterSnapshot(
                JaChapterState.READY,
                listOf(JaChapter(0L, "Intro"), JaChapter(120_000L, "Later")),
                null,
            ),
            parsed.workChapters,
        )

        val legacyWithoutChapters = """
            <h1 class="page-title">Legacy</h1>
            <div class="entry-content"><p>RJ Code: RJ01258546</p></div>
            <ul id="basic-playlist"><li><a data-url="https://files.example/old.mp3">1</a></li></ul>
        """.trimIndent()
        assertNull(parseJaArticle(legacyWithoutChapters, "606", allowLegacy = true).workChapters)
    }

    @Test
    fun singlePlayerFallsBackToBasicWhenPlyrHasNoValidRows() {
        val emptyPlyr = """<table id="plyr-chapter-playlist"><tr><th>Header</th></tr></table>"""
        val basic = chapterTable("basic-chapter-playlist", "Basic")
        val article = parseJaArticle(singlePlayerHtml + emptyPlyr + basic, "135575")
        assertEquals(listOf(JaChapter(0, "Basic")), article.media.single().chapters)
        assertEquals(JaChapterState.READY, article.workChapters?.state)
    }

    @Test
    fun singlePlayerPrefersOnePlyrTableAndRejectsDuplicatesInTheSelectedTableType() {
        val plyr = chapterTable("plyr-chapter-playlist", "Plyr")
        val basic = chapterTable("basic-chapter-playlist", "Basic")
        val preferred = parseJaArticle(singlePlayerHtml + plyr + basic, "135575")
        assertEquals(listOf(JaChapter(0, "Plyr")), preferred.workChapters?.chapters)

        for (tables in listOf(plyr + plyr + basic, basic + basic)) {
            val ambiguous = parseJaArticle(singlePlayerHtml + tables, "135575")
            assertNull(ambiguous.media.single().chapters)
            assertNull(ambiguous.workChapters)
        }
    }

    @Test
    fun legacyPageRejectsMoreThanOnePopulatedChapterTableAcrossBothTypes() {
        val tables = chapterTable("plyr-chapter-playlist", "Plyr") + chapterTable("basic-chapter-playlist", "Basic")
        val ambiguous = parseJaArticle("""<h1 class="page-title">RJ01258546</h1>""" + tables, "606", allowLegacy = true)
        assertNull(ambiguous.workChapters)
    }

    private val singlePlayerHtml = """
        <h1 class="page-title">RJ01258546</h1>
        <div class="cleanPlayer"><audio src="https://files.example/a.mp3"></audio></div>
    """.trimIndent()

    private fun chapterTable(id: String, title: String) = """
        <table id="$id">
          <tr><td class="chapter_list chapter_title"><a data-value="0">$title</a></td></tr>
        </table>
    """.trimIndent()

    @Test
    fun jaAudioIdentityDispatchesSplitThenFileThenAudioAndNeverConfusesWorknoWithPostId() {
        fun row(remoteUrl: String?, workno: String? = "RJ01234567", fileKey: String? = "dir/a.mp3") = QueuedTrack(
            queueItemId = 1L,
            position = 0,
            trackId = null,
            source = TrackSource.JAPANESE_ASMR,
            title = "item",
            artist = null,
            durationMs = 0L,
            coverUri = null,
            localUri = null,
            bvid = null,
            cid = null,
            page = null,
            remoteUrl = remoteUrl,
            referer = null,
            workno = workno,
            fileKey = fileKey,
        )

        val splitUri = jaSplitChapterIdentity("RJ01234567", "dir/a & b=1?.mp3", "v+1#2")
        assertTrue(splitUri.startsWith("japaneseasmr://split?"))
        val parsedSplit = ("https://placeholder/" + splitUri.removePrefix("japaneseasmr://")).toHttpUrl()
        assertEquals("RJ01234567", parsedSplit.queryParameter("rj"))
        assertEquals("dir/a & b=1?.mp3", parsedSplit.queryParameter("source"))
        assertEquals("v+1#2", parsedSplit.queryParameter("version"))

        assertEquals(splitUri, row(splitUri).jaAudioIdentity())
        val fileUri = "japaneseasmr://file?rj=RJ01234567&path=dir%2Fa.mp3"
        assertEquals(fileUri, row(fileUri).jaAudioIdentity())
        assertEquals("japaneseasmr://audio?post=135575&media=t:key", row(null, "135575", "t:key").jaAudioIdentity())
        assertEquals(
            "japaneseasmr://audio?post=135575&media=t:key",
            row("japaneseasmr://audio?post=135575&media=t:key", workno = null, fileKey = null).jaAudioIdentity(),
        )
    }
}
