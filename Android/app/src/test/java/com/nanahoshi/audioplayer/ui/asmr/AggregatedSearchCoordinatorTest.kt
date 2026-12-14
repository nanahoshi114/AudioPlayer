package com.nanahoshi.audioplayer.ui.asmr

import com.nanahoshi.audioplayer.bilibili.BiliPart
import com.nanahoshi.audioplayer.bilibili.BiliVideoHit
import com.nanahoshi.audioplayer.data.SearchOrigin
import com.nanahoshi.audioplayer.youtube.YouTubeVideo
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class AggregatedSearchCoordinatorTest {
    private val history = mutableListOf<Pair<String, String>>()
    private val calls = IntArray(3)
    private var historyEnabled = true
    private var failBili = false
    private val work = OnlineHit("RJ01234567", "work", "", emptyList(), emptyList(), "", null)
    private val video = BiliVideoHit("BV1", "video", "", "", 1000)

    private fun CoroutineScope.coordinator(
        beforeYoutube: suspend () -> Unit = {},
        beforeWork: suspend (String) -> Unit = {},
    ) =
        AggregatedSearchCoordinator(
            this,
            works = { query ->
                calls[0]++
                beforeWork(query)
                SearchPreview(List(8) { work.copy(title = query) })
            },
            bilibili = {
                calls[1]++
                if (failBili) error("rate limited")
                SearchPreview(listOf(video))
            },
            youtube = {
                calls[2]++
                beforeYoutube()
                SearchPreview(listOf(YouTubeVideo("id", it)))
            },
            failureMessage = "failed",
            historyEnabled = { historyEnabled },
            record = { scope, query, _ -> history += scope to query },
        )

    @Test fun concurrentTypedSectionsAndPreviewCap() = runBlocking {
        val pending = CompletableDeferred<Unit>()
        val c = coordinator { pending.await() }
        c.search("  music ")
        yield()
        assertEquals(SectionState.Loading, c.state.value.works)
        assertEquals(listOf(video), (c.state.value.bilibili as SectionState.Success).items)
        assertEquals("music", (c.state.value.youtube as SectionState.Success).items.single().title)
        pending.complete(Unit)
        yield()
        val preview = c.state.value.works as SectionState.Success
        assertEquals(5, preview.items.size)
        assertTrue(preview.hasMore)
        assertEquals("RJ01234567", preview.items.first().sourceId)
    }

    @Test fun partialFailureAndRetryAreIsolated() = runBlocking {
        failBili = true
        val c = coordinator()
        c.search("music")
        yield()
        val before = c.state.value
        assertEquals(SectionState.Error("failed"), before.bilibili)
        assertTrue(before.works is SectionState.Success)
        failBili = false
        c.retrySection(AggregatedSectionType.BILIBILI)
        yield()
        assertArrayEquals(intArrayOf(1, 2, 1), calls)
        assertSame(before.youtube, c.state.value.youtube)
        assertTrue(c.state.value.bilibili is SectionState.Success)
        assertEquals(1, history.size)
    }

    @Test fun lateNonCooperativeResultCannotReplaceNewSearch() = runBlocking {
        val pending = CompletableDeferred<Unit>()
        var cancelled = false
        val c = coordinator {
            if (it == "old") {
                withContext(NonCancellable) { pending.await() }
                cancelled = !currentCoroutineContext().isActive
            }
        }
        c.search("old")
        yield()
        c.search("new")
        yield()
        pending.complete(Unit)
        yield()
        assertTrue(cancelled)
        assertEquals(2L, c.state.value.revision)
        assertEquals("new", (c.state.value.works as SectionState.Success).items.first().title)
        c.search(" ")
        assertEquals(SectionState.Idle, c.state.value.works)
    }

    @Test fun onlyAdmittedManualSearchGoesToAllHistory() = runBlocking {
        val c = coordinator()
        c.search("private", SearchOrigin.CLIPBOARD)
        c.search("auto", SearchOrigin.AUTOMATIC)
        c.search("https://example.org")
        c.search("RJ01234567")
        c.search("  piano music  ")
        yield()
        assertEquals(listOf("all" to "piano music"), history)
    }

    @Test fun optedOutSearchStillRunsWithoutRecording() = runBlocking {
        historyEnabled = false
        val c = coordinator()
        c.search("music")
        historyEnabled = true
        yield()
        assertTrue(history.isEmpty())
        assertArrayEquals(intArrayOf(1, 1, 1), calls)
    }

    @Test fun multiPartRequiresPicker() {
        val part = BiliPart("BV1", 1, 1, "one", "", 10, "")
        assertEquals(BiliPlaybackChoice.Unavailable, biliPlaybackChoice(emptyList()))
        assertEquals(BiliPlaybackChoice.Single(part), biliPlaybackChoice(listOf(part)))
        val parts = listOf(part, part.copy(cid = 2, page = 2))
        assertEquals(BiliPlaybackChoice.PickPart(parts), biliPlaybackChoice(parts))
    }

    @Test fun clearYoutubePreservesQueryRevisionAndOtherSections() = runBlocking {
        val c = coordinator()
        c.search("music")
        yield()
        val before = c.state.value
        assertTrue(before.youtube is SectionState.Success)
        c.clearSection(AggregatedSectionType.YOUTUBE)
        assertEquals(before.copy(youtube = SectionState.Idle), c.state.value)
    }

    @Test fun clearYoutubeRejectsLateNonCooperativeResult() = runBlocking {
        val pending = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        val c = coordinator(beforeYoutube = {
            withContext(NonCancellable) { pending.await() }
            returned.complete(Unit)
        })
        c.search("music")
        yield()
        val before = c.state.value
        assertEquals(SectionState.Loading, before.youtube)
        c.clearSection(AggregatedSectionType.YOUTUBE)
        pending.complete(Unit)
        returned.await()
        assertEquals(before.copy(youtube = SectionState.Idle), c.state.value)
        c.retrySection(AggregatedSectionType.YOUTUBE)
        yield()
        assertTrue(c.state.value.youtube is SectionState.Success)
        assertArrayEquals(intArrayOf(1, 1, 2), calls)
    }
}
