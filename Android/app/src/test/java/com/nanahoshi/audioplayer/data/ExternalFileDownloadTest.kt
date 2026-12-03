package com.nanahoshi.audioplayer.data

import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.data.db.FileKind
import com.nanahoshi.audioplayer.dlsite.RemotePreview
import com.nanahoshi.audioplayer.dlsite.SignedPlayFile
import com.nanahoshi.audioplayer.dlsite.isTrustedDlsitePlayHost
import com.nanahoshi.audioplayer.text.TextRef
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class ExternalFileDownloadTest {
    @Test fun previewReportsClippingSeparatelyFromContent() {
        assertEquals(RemoteTextPreview("abc"), "abc".byteInputStream().readRemoteTextPreview(3))
        assertEquals(RemoteTextPreview("abc", clipped = true), "abcd".byteInputStream().readRemoteTextPreview(3))
        assertEquals(RemoteTextPreview(""), "".byteInputStream().readRemoteTextPreview(3))
    }

    @get:Rule val temp = TemporaryFolder()
    private fun preview(authed: Boolean = false) = RemotePreview("book.pdf", "https://stale.invalid/private", FileKind.OTHER,
        "https://play.dlsite.com/", authed, "RJ123456", "book.pdf")
    private fun response(chain: Interceptor.Chain, status: Int = 200, location: String? = null) = Response.Builder()
        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
        .body("%PDF-fixture".toResponseBody("application/pdf".toMediaType()))
        .apply { location?.let { header("Location", it) } }.build()

    @Test fun refreshesExpiredAuthorizationOnceAndUsesFreshIdentity() = runBlocking {
        for (status in listOf(401, 403, 404)) {
            val issued = mutableListOf<SignedPlayFile>()
            var calls = 0
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                calls++
                assertEquals("media.dlsite.com", chain.request().url.host)
                assertEquals("fixture=${issued.size}", chain.request().header("Cookie"))
                response(chain, if (calls == 1) status else 200)
            }.build()
            val downloader = ExternalFileDownloader(client) { work, key, failedSign ->
                assertEquals("RJ123456", work)
                assertEquals("book.pdf", key)
                assertSame(issued.lastOrNull(), failedSign)
                SignedPlayFile(
                    "https://media.dlsite.com/optimized/book.pdf", "fixture=${issued.size + 1}",
                    sessionGeneration = 3, signId = issued.size + 1L,
                ).also(issued::add)
            }
            val target = temp.newFile()
            downloader.download(preview(true), target) { _, _ -> }
            assertEquals(2, issued.size)
            assertEquals(2, calls)
            assertEquals("%PDF-fixture", target.readText())
        }
    }

    @Test fun redirectChecksCookieScopeOnEveryHop() = runBlocking {
        val url = "https://media.dlsite.com/optimized/book.pdf".toHttpUrl()
        val seen = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            seen += chain.request().header("Cookie")
            when (seen.size) {
                1 -> response(chain, 302, "/optimized/alternative.pdf")
                2 -> response(chain, 302, "/other/book.pdf")
                3 -> response(chain, 302, "https://other.dlsite.com/optimized/book.pdf")
                else -> response(chain)
            }
        }.build()
        val downloader = ExternalFileDownloader(client) { _, _, _ ->
            SignedPlayFile(url, listOf(Cookie.parse(url, "fixture=value; Domain=dlsite.com; Path=/optimized/; Secure")!!))
        }
        downloader.download(preview(true), temp.newFile()) { _, _ -> }
        assertEquals(listOf("fixture=value", "fixture=value", null, null), seen)
    }

    @Test fun stopsBeforeRequestingAnInsecureRedirect() = runBlocking {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain -> calls++; response(chain, 302, "http://example.invalid/book.pdf") }.build()
        val downloader = ExternalFileDownloader(client) { _, _, _ -> error("anonymous request must not sign") }
        assertTrue(runCatching { downloader.download(preview(), temp.newFile()) { _, _ -> } }.isFailure)
        assertEquals(1, calls)
    }

    @Test fun insufficientSpaceDoesNotWriteAResponseBody() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { response(it) }.build()
        val downloader = ExternalFileDownloader(client, usableSpace = { 0L }) { _, _, _ -> error("must not sign") }
        val target = temp.newFile()
        val failure = runCatching { downloader.download(preview(), target) { _, _ -> } }.exceptionOrNull()
        assertTrue(failure is ExternalFileException)
        assertEquals(0, target.length())
    }

    @Test fun cancellationStopsCopyingBeforeTheRemainingFileIsPublished() = runBlocking {
        val output = ByteArrayOutputStream()
        val job = launch(start = CoroutineStart.LAZY) {
            val active = currentCoroutineContext()[Job]!!
            copyExternalBytes(ByteArrayInputStream(ByteArray(1024 * 1024)), output, 1024L * 1024) { _, _ ->
                active.cancel()
            }
        }
        job.start(); job.join()
        assertTrue(job.isCancelled)
        assertTrue(output.size() in 1 until 1024 * 1024)
    }

    @Test fun truncatedResponseCannotBeAcceptedAsACompleteFile() = runBlocking {
        val failure = runCatching { copyExternalBytes(ByteArrayInputStream(byteArrayOf(1)), ByteArrayOutputStream(), 10) { _, _ -> } }
        assertTrue(failure.isFailure)
    }

    @Test fun missingWorkAuthorizationFailsWithSpecificMessageBeforeAnyRequest() = runBlocking {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain -> calls++; response(chain) }.build()
        val downloader = ExternalFileDownloader(client) { _, _, _ -> error("must not sign") }
        val failure = runCatching { downloader.download(preview(true).copy(workno = null), temp.newFile()) { _, _ -> } }.exceptionOrNull()
        assertTrue(failure is ExternalFileException)
        assertEquals(TextRef.Res(R.string.external_file_reopen_work), (failure as ExternalFileException).userText)
        assertEquals(0, calls)
    }

    @Test fun trustedPlayHostsRejectLookalikesAndAddresses() {
        for (host in listOf("dlsite.com", "play.dlsite.com", "media.play.dlsite.com", "PLAY.DLSITE.COM")) {
            assertTrue(host, isTrustedDlsitePlayHost(host))
        }
        for (host in listOf(
            "play.dlsite.com.evil.com", "fake-dlsite.com", "dlsite.com.evil", "notdlsite.com",
            "127.0.0.1", "[::1]", "play.dlsite.com.", "",
        )) {
            assertFalse(host, isTrustedDlsitePlayHost(host))
        }
    }

    @Test fun downloadFileRejectsUntrustedSignedHostBeforeAnyRequest() = runBlocking {
        var calls = 0
        var signs = 0
        val client = OkHttpClient.Builder().addInterceptor { chain -> calls++; response(chain) }.build()
        val downloader = ExternalFileDownloader(client) { _, _, _ ->
            signs++
            SignedPlayFile("https://evil.example/optimized/book.pdf", "fixture=value")
        }
        val dir = temp.newFolder("untrusted-sign")
        val failure = runCatching { downloader.downloadFile(preview(true), File(dir, "book.pdf")) }.exceptionOrNull()
        assertTrue(failure is ExternalFileException)
        assertEquals(1, signs)
        assertEquals(0, calls)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test fun downloadFileReSignsOnceAfterUnauthorized() = runBlocking {
        var signs = 0
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            assertEquals("media.dlsite.com", chain.request().url.host)
            assertEquals("fixture=$signs", chain.request().header("Cookie"))
            response(chain, if (calls == 1) 401 else 200)
        }.build()
        val downloader = ExternalFileDownloader(client) { _, _, _ ->
            signs++
            SignedPlayFile("https://media.dlsite.com/optimized/book.pdf", "fixture=$signs")
        }
        val target = File(temp.newFolder("re-sign"), "book.pdf")
        downloader.downloadFile(preview(true), target)
        assertEquals(2, signs)
        assertEquals(2, calls)
        assertEquals("%PDF-fixture", target.readText())
    }

    @Test fun downloadFileGivesUpAfterASingleReSignRetry() = runBlocking {
        var signs = 0
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain -> calls++; response(chain, 403) }.build()
        val downloader = ExternalFileDownloader(client) { _, _, _ ->
            signs++
            SignedPlayFile("https://media.dlsite.com/optimized/book.pdf", "fixture=$signs")
        }
        val dir = temp.newFolder("re-sign-limit")
        val failure = runCatching { downloader.downloadFile(preview(true), File(dir, "book.pdf")) }.exceptionOrNull()
        assertTrue(failure is ExternalFileException)
        assertEquals(2, signs)
        assertEquals(2, calls)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test fun downloadFileDropsMediaCookieWhenRedirectedToAnotherOrigin() = runBlocking {
        val urls = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            urls += chain.request().url.toString()
            if (chain.request().url.host == "media.dlsite.com") {
                assertEquals("fixture=value", chain.request().header("Cookie"))
                response(chain, 302, "https://cdn.example.invalid/book.pdf")
            } else {
                assertNull(chain.request().header("Cookie"))
                response(chain)
            }
        }.build()
        val downloader = ExternalFileDownloader(client) { _, _, _ ->
            SignedPlayFile("https://media.dlsite.com/optimized/book.pdf", "fixture=value")
        }
        val target = File(temp.newFolder("redirect"), "book.pdf")
        downloader.downloadFile(preview(true), target)
        assertEquals(2, urls.size)
        assertEquals("%PDF-fixture", target.readText())
    }

    @Test fun downloadFileEnforcesContentLengthLimitAndRemovesPartialFile() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(ByteArray(10).toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }.build()
        val downloader = ExternalFileDownloader(client) { _, _, _ -> error("must not sign") }
        val dir = temp.newFolder("content-length")
        val target = File(dir, "cover.jpg")
        val failure = runCatching { downloader.downloadFile(preview(), target, maxBytes = 5L) }.exceptionOrNull()
        assertTrue(failure is ExternalFileException)
        assertFalse(target.exists())
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test fun downloadFileEnforcesStreamedBodyLimitWithoutContentLength() = runBlocking {
        val streamed = object : ResponseBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength(): Long = -1L
            override fun source(): BufferedSource = Buffer().write(ByteArray(10))
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(streamed)
                .build()
        }.build()
        val downloader = ExternalFileDownloader(client) { _, _, _ -> error("must not sign") }
        val dir = temp.newFolder("streamed")
        val target = File(dir, "cover.jpg")
        val failure = runCatching { downloader.downloadFile(preview(), target, maxBytes = 5L) }.exceptionOrNull()
        assertTrue(failure is ExternalFileException)
        assertFalse(target.exists())
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }
}
