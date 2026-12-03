package com.nanahoshi.audioplayer.asmr

import com.nanahoshi.audioplayer.fakeHttpClient
import com.nanahoshi.audioplayer.textHttpReply
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class AsmrClientTest {
    @Test
    fun workInfoUsesOnlyIndexedLanguageEditionsAndPreservesWorkNumbers() = runBlocking {
        val http = fakeHttpClient { request ->
            if (request.url.encodedPath.startsWith("/api/workInfo/")) {
                textHttpReply("""
                    {
                        "id":1234567,"source_id":"RJ01234567","title":"Translated work",
                        "original_workno":"rj01234566","translation_info":{"lang":"CHI_HANT"},
                        "other_language_editions_in_db":[
                            {"source_id":"rj01234566","lang":"日本語","title":"JP Title"},
                            {"workno":"RJ1234566","lang":"JPN","label":"Duplicate"},
                            {"source_id":"RJ01234570","lang":"简体中文","title":"SC Title"},
                            {"source_id":"RJ01234571","lang":"繁體中文","title":"TC Title"},
                            {"workno":"RJ01234568","lang":["ENG"],"label":"English"},
                            {"workno":"invalid"}
                        ],
                        "language_editions":[{"workno":"RJ01234569","lang":"CHI_HANS"}]
                    }
                """.trimIndent())
            } else textHttpReply("[]")
        }
        val client = AsmrClient(root = http, mirrors = listOf("https://m1.test"))
        val work = client.loadWork("RJ01234567")
        assertEquals("RJ01234567", client.cachedSourceId(work.id))
        assertEquals("RJ01234566", work.originalWorkno)
        assertEquals("CHI_HANT", work.translationLang)
        assertEquals(listOf(
            AsmrLanguageEdition("RJ01234566", "JPN", "日本語", inDb = true),
            AsmrLanguageEdition("RJ01234570", "CHI_HANS", "简体中文", inDb = true),
            AsmrLanguageEdition("RJ01234571", "CHI_HANT", "繁體中文", inDb = true),
            AsmrLanguageEdition("RJ01234568", "ENG", "English", inDb = true),
        ), work.languageEditions)
    }

    @Test
    fun missingTranslationFieldsLeaveWorkEditionDefaults() = runBlocking {
        val http = fakeHttpClient { request ->
            if (request.url.encodedPath.startsWith("/api/workInfo/")) {
                textHttpReply("""{"id":1,"other_language_editions_in_db":null,"original_workno":null}""")
            } else textHttpReply("[]")
        }
        val work = AsmrClient(root = http, mirrors = listOf("https://m1.test")).loadWork("RJ000001")
        assertTrue(work.languageEditions.isEmpty())
        assertNull(work.originalWorkno)
        assertNull(work.translationLang)
    }
    @Test
    fun transferHttpClientPreservesLongTimeoutsWhileApiClientFailsFast() {
        val client = AsmrClient()
        assertEquals(20_000, client.httpClient().connectTimeoutMillis)
        assertEquals(60_000, client.httpClient().readTimeoutMillis)
        assertEquals(6_000, client.apiHttpClient().connectTimeoutMillis)
        assertEquals(8_000, client.apiHttpClient().readTimeoutMillis)
        assertEquals(8_000, client.apiHttpClient().callTimeoutMillis)
    }

    @Test
    fun malformed200BodyFallsBackToNextMirror() = runBlocking {
        val visited = mutableListOf<String>()
        val http = fakeHttpClient { request ->
            visited += request.url.host
            when (request.url.host) {
                "m1.test" -> textHttpReply("<html>Cloudflare challenge</html>", code = 200, contentType = "text/html")
                "m2.test" -> textHttpReply("not-json-garbage", code = 200)
                else -> textHttpReply("""{"id":123456,"source_id":"RJ123456","title":"Recovered"}""")
            }
        }
        val client = AsmrClient(
            root = http,
            mirrors = listOf("https://m1.test", "https://m2.test", "https://m3.test"),
        )
        val work = client.preview("RJ123456")
        assertEquals("Recovered", work.title)
        assertEquals(listOf("m1.test", "m2.test", "m3.test"), visited)
    }

    @Test
    fun malformed200ArrayFallsBackToNextMirrorForTracks() = runBlocking {
        val visited = mutableListOf<String>()
        val http = fakeHttpClient { request ->
            visited += request.url.host
            when (request.url.host) {
                "m1.test" -> textHttpReply("""{"error":"unexpected object"}""", code = 200)
                else -> textHttpReply("""[{"type":"audio","title":"track.mp3","mediaStreamUrl":"https://cdn.test/track.mp3","duration":12.0,"hash":"h1"}]""")
            }
        }
        val client = AsmrClient(
            root = http,
            mirrors = listOf("https://m1.test", "https://m2.test"),
        )
        val nodes = client.trackTree(123456L)
        assertEquals(1, nodes.size)
        assertEquals("track.mp3", nodes.single().title)
        assertEquals(listOf("m1.test", "m2.test"), visited)
    }

    @Test
    fun terminal404And400StopFailoverImmediately() = runBlocking {
        val visited = mutableListOf<String>()
        val http = fakeHttpClient { request ->
            visited += "${request.url.host}:${request.url.encodedPath}"
            if ("RJ999999" in request.url.encodedPath) {
                textHttpReply("""{"error":"未找到该音声"}""", code = 404)
            } else {
                textHttpReply("""{"error":"bad id"}""", code = 400)
            }
        }
        val client = AsmrClient(
            root = http,
            mirrors = listOf("https://m1.test", "https://m2.test", "https://m3.test"),
        )
        val missing = client.lookupCatalog("RJ999999")
        assertEquals(CatalogLookup.Missing, missing)
        assertEquals(1, visited.size)

        visited.clear()
        val badRequest = runCatching { client.trackTree(1L) }.exceptionOrNull() as AsmrException
        assertEquals(AsmrErrorKind.OTHER, badRequest.kind)
        assertEquals(1, visited.size)
    }

    @Test
    fun aggregateOperationDeadlineStopsRemainingMirrors() = runBlocking {
        val now = AtomicLong(0L)
        val attempts = AtomicInteger(0)
        val http = fakeHttpClient { _ ->
            attempts.incrementAndGet()
            now.addAndGet(8_000L)
            throw IOException("timed out")
        }
        val client = AsmrClient(
            root = http,
            mirrors = listOf("https://m1.test", "https://m2.test", "https://m3.test", "https://m4.test"),
            operationDeadlineMs = 20_000L,
            clockMs = { now.get() },
        )
        val lookup = client.lookupCatalog("RJ123456")
        assertEquals(CatalogLookup.Unknown, lookup)
        // 0->8s (attempt 1), 8->16s (attempt 2), 16->24s (attempt 3); remaining <= 0 before attempt 4.
        assertEquals(3, attempts.get())
    }

    @Test
    fun slowMirrorTimesOutWithinShortAttemptBudgetAndFallsBack() = runBlocking {
        val visited = mutableListOf<String>()
        val http = fakeHttpClient { request ->
            visited += request.url.host
            if (request.url.host == "m1.test") {
                Thread.sleep(400L)
                textHttpReply("""{"id":1,"source_id":"RJ000001","title":"Too Late"}""")
            } else {
                textHttpReply("""{"id":1,"source_id":"RJ000001","title":"Fast Mirror"}""")
            }
        }
        val client = AsmrClient(
            root = http,
            mirrors = listOf("https://m1.test", "https://m2.test"),
            apiConnectTimeoutMs = 80L,
            apiReadTimeoutMs = 80L,
            apiCallTimeoutMs = 80L,
            operationDeadlineMs = 1_000L,
        )
        val work = client.preview("RJ000001")
        assertEquals("Fast Mirror", work.title)
        assertEquals(listOf("m1.test", "m2.test"), visited)
    }

    @Test
    fun lookupCatalogReturnsUnknownOnAllGarbageOrNetworkFailureAndRethrowsCancellation() = runBlocking {
        val garbageClient = AsmrClient(
            root = fakeHttpClient { textHttpReply("<html>bad</html>", code = 200, contentType = "text/html") },
            mirrors = listOf("https://m1.test", "https://m2.test"),
        )
        assertEquals(CatalogLookup.Unknown, garbageClient.lookupCatalog("RJ123456"))

        val slowClient = AsmrClient(
            root = fakeHttpClient {
                Thread.sleep(300L)
                textHttpReply("""{"id":1,"source_id":"RJ123456","title":"Slow"}""")
            },
            mirrors = listOf("https://m1.test"),
            apiCallTimeoutMs = 1_000L,
            operationDeadlineMs = 2_000L,
        )
        val job = async { slowClient.lookupCatalog("RJ123456") }
        delay(20L)
        job.cancel()
        val cancelled = runCatching { job.await() }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
    }
}
