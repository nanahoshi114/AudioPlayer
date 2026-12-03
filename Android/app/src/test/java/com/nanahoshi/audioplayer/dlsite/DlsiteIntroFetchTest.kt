package com.nanahoshi.audioplayer.dlsite

import com.nanahoshi.audioplayer.fakeHttpClient
import com.nanahoshi.audioplayer.textHttpReply
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DlsiteIntroFetchTest {
    @Test
    fun fetchesOnlyPublicProductAndHtmlPreservesZerosAndCachesPositiveIntro() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val client = introClient { request ->
            requests += request
            when (request.url.encodedPath) {
                "/maniax/api/=/product.json" -> {
                    assertEquals(WORKNO, request.url.queryParameter("workno"))
                    textHttpReply("""
                        [{"workno":"RJ1234567","site_id":"girls","intro_s":"Short &amp; sweet",
                          "intro":"Product body","genres":[{"name":"Healing"}],
                          "creaters":{"voice_by":[{"name":"Dedicated cast field"}]}}]
                    """.trimIndent())
                }
                "/girls/work/=/product_id/RJ01234567.html/" -> textHttpReply("""
                    <h1 id="work_name">Page title</h1>
                    <div class="work_parts_container">Full story<br>Next line</div>
                    <iframe src="https://chobit.cc/embed/123/456"></iframe>
                """.trimIndent())
                else -> error("Unexpected storefront endpoint")
            }
        }

        assertNull(client.cachedIntro("01234567"))
        assertNull(client.fetchIntro("01234567"))
        assertNull(client.fetchIntro("https://www.dlsite.com/work/$WORKNO"))
        assertTrue(requests.isEmpty())

        val expected = DlsiteWorkIntro(WORKNO, "Page title", listOf("Healing"), "Short & sweet", "Full story\nNext line")
        assertEquals(expected, client.fetchIntro("rj01234567"))
        assertEquals(expected, client.cachedIntro("RJ1234567"))
        assertEquals(expected, client.fetchIntro(WORKNO))
        assertEquals(2, requests.size)
        assertEquals(
            setOf("workno", "title", "tags", "shortIntro", "fullIntro"),
            DlsiteWorkIntro::class.java.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }.map { it.name }.toSet(),
        )
    }

    @Test
    fun doesNotCacheEmptyOrTitleOnlyResponses() = runBlocking {
        val product = "/maniax/api/=/product.json"
        var titleOnly = false
        var requests = 0
        val client = introClient { request ->
            requests++
            when (request.url.encodedPath) {
                product -> textHttpReply(if (titleOnly) """[{"workno":"RJ01234567","work_name":"Work"}]""" else "[]")
                "/maniax/work/=/product_id/RJ01234567.html/" -> textHttpReply("<html></html>")
                else -> error("Unexpected storefront endpoint")
            }
        }
        assertNull(client.fetchIntro(WORKNO))
        assertNull(client.cachedIntro(WORKNO))
        titleOnly = true
        assertEquals(DlsiteWorkIntro(WORKNO, title = "Work"), client.fetchIntro(WORKNO))
        assertNull(client.cachedIntro(WORKNO))
        assertEquals(DlsiteWorkIntro(WORKNO, title = "Work"), client.fetchIntro(WORKNO))
        assertEquals(6, requests)
    }

    @Test
    fun retainsProductIntroAcrossHtmlFailureAndTimeout() = runBlocking {
        for (stallPage in listOf(false, true)) {
            val release = CountDownLatch(1)
            val client = introClient { request ->
                when (request.url.encodedPath) {
                    "/maniax/api/=/product.json" -> textHttpReply("""
                        [{"workno":"RJ01234567","work_name":"Product title",
                          "intro_s":"Product short","intro":"Product long"}]
                    """.trimIndent())
                    "/maniax/work/=/product_id/RJ01234567.html/" -> {
                        if (stallPage) check(release.await(10, TimeUnit.SECONDS))
                        textHttpReply("<div class='work_parts_container'>Unavailable page</div>", code = 503)
                    }
                    else -> error("Unexpected storefront endpoint")
                }
            }
            try {
                val result = withTimeout(7_000L) { client.fetchIntro(WORKNO) }
                assertEquals(DlsiteWorkIntro(WORKNO, "Product title", emptyList(), "Product short", "Product long"), result)
                assertEquals(result, client.cachedIntro(WORKNO))
            } finally {
                release.countDown()
            }
        }
    }

    private fun introClient(reply: (Request) -> com.nanahoshi.audioplayer.FakeHttpReply): DlsiteClient {
        val http = fakeHttpClient { request ->
            assertEquals("www.dlsite.com", request.url.host)
            assertEquals("adultchecked=1", request.header("Cookie"))
            reply(request)
        }
        return DlsiteClient(
            readStoredSession = { error("Public lookup must never read the user's session") },
            saveStoredSession = { error("Public lookup must never save a session") },
            clearStoredSession = { error("Public lookup must never clear a session") },
            root = http,
        )
    }

    private companion object {
        const val WORKNO = "RJ01234567"
    }
}
